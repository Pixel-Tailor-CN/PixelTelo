package vip.mystery0.pixel.telo.provider

import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore as Diagnostics
import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Directory
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.BuildConfig
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.model.NumberLabelPresentation
import vip.mystery0.pixel.telo.data.preferences.LocalNumberLabelPreferences
import vip.mystery0.pixel.telo.data.repository.LocalNumberLabelRepository
import vip.mystery0.pixel.telo.data.repository.SpamNumberRepository

class TeloDirectoryProvider : ContentProvider(), KoinComponent {
    companion object {
        private const val TAG = "TeloDirectoryProvider"
        const val MATCH_DIRECTORIES = 1
        const val MATCH_PHONE_LOOKUP = 2
        const val MATCH_CONTACT_LOOKUP = 3
        private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.provider"

        private val DIRECTORY_COLUMNS = arrayOf(
            Directory.ACCOUNT_NAME,
            Directory.ACCOUNT_TYPE,
            Directory.DISPLAY_NAME,
            Directory.PACKAGE_NAME,
            Directory.TYPE_RESOURCE_ID,
            Directory.EXPORT_SUPPORT,
            Directory.SHORTCUT_SUPPORT,
            Directory.PHOTO_SUPPORT,
            Directory.DIRECTORY_AUTHORITY
        )

        private val PHONE_COLUMNS = arrayOf(
            Data._ID,
            Data.MIMETYPE,
            Data.CONTACT_ID,
            Contacts.LOOKUP_KEY,
            Contacts.DISPLAY_NAME,
            PhoneLookup.DISPLAY_NAME,
            PhoneLookup.NUMBER,
            PhoneLookup.TYPE,
            PhoneLookup.LABEL,
            Phone.NUMBER,
            Phone.TYPE,
            Phone.LABEL
        )

        /** 本地标签并行查询的有界超时，超时按无标签处理，不得拖慢 checkSpam。 */
        private const val LOCAL_LABEL_LOOKUP_TIMEOUT_MS = 100L
    }

    private val spamNumberRepository: SpamNumberRepository by inject()
    private val localNumberLabelRepository: LocalNumberLabelRepository by inject()
    private val localNumberLabelPreferences: LocalNumberLabelPreferences by inject()

    private val MATCHER = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "directories", MATCH_DIRECTORIES)
        addURI(AUTHORITY, "phone_lookup/*", MATCH_PHONE_LOOKUP)
        addURI(AUTHORITY, "data/phones/filter/*", MATCH_PHONE_LOOKUP)
        addURI(AUTHORITY, "contacts/lookup/*", MATCH_CONTACT_LOOKUP)
        addURI(AUTHORITY, "contacts/lookup/*/#", MATCH_CONTACT_LOOKUP)
        addURI(AUTHORITY, "*", MATCH_PHONE_LOOKUP)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val match = MATCHER.match(uri)
        Log.d(TAG, "Query received: match=$match")
        Diagnostics.recordInfo("directory match=$match")
        return try {
            when (match) {
                MATCH_DIRECTORIES -> handleDirectoriesQuery(projection)
                MATCH_PHONE_LOOKUP -> handlePhoneLookup(uri, projection)
                MATCH_CONTACT_LOOKUP -> handleContactLookup(uri, projection)
                else -> {
                    Log.w(TAG, "Unsupported query: match=$match")
                    null
                }
            }
        } catch (e: Exception) {
            Diagnostics.recordError("directory match=$match", e)
            throw e
        }
    }

    private fun handleDirectoriesQuery(projection: Array<out String>?): Cursor {
        val columns = projection ?: DIRECTORY_COLUMNS
        val cursor = MatrixCursor(columns)
        val values = mapOf(
            Directory.ACCOUNT_NAME to "TeloLocal",
            Directory.ACCOUNT_TYPE to BuildConfig.APPLICATION_ID,
            Directory.DISPLAY_NAME to "Pixel Telo",
            Directory.PACKAGE_NAME to BuildConfig.APPLICATION_ID,
            Directory.TYPE_RESOURCE_ID to R.string.app_name,
            Directory.EXPORT_SUPPORT to Directory.EXPORT_SUPPORT_ANY_ACCOUNT,
            Directory.SHORTCUT_SUPPORT to Directory.SHORTCUT_SUPPORT_NONE,
            Directory.PHOTO_SUPPORT to Directory.PHOTO_SUPPORT_NONE,
            Directory.DIRECTORY_AUTHORITY to AUTHORITY
        )
        cursor.addProjectionAwareRow(columns, values)
        return cursor
    }

    // 号码查询逻辑：同时兼容 PhoneLookup 和 CommonDataKinds.Phone.CONTENT_FILTER_URI 转发路径。
    private fun handlePhoneLookup(uri: Uri, projection: Array<out String>?): Cursor {
        val phoneNumber = uri.lastPathSegment ?: return emptyCursor(projection)
        return queryPhoneNumber(phoneNumber, projection)
    }

    // 联系人详情回查逻辑：Dialer 会使用我们返回的 LOOKUP_KEY 再次查询联系人详情。
    private fun handleContactLookup(uri: Uri, projection: Array<out String>?): Cursor {
        val lookupKey = uri.pathSegments.getOrNull(2)
        val phoneNumber = lookupKey?.removePrefix("telo:").takeUnless { it == lookupKey }
            ?: return emptyCursor(projection)
        return queryPhoneNumber(phoneNumber, projection)
    }

    private fun queryPhoneNumber(filter: String, projection: Array<out String>?): Cursor {
        val columns = projection ?: PHONE_COLUMNS
        val emptyCursor = MatrixCursor(columns)
        Log.d(TAG, "Looking up number")

        return runBlocking(Dispatchers.IO) {
            coroutineScope {
                // 本地标签只并行增强展示，识别仍完整走 checkSpam，不得回写 CheckResult。
                val localLabelDeferred = if (localNumberLabelPreferences.enabled.value) {
                    async {
                        withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) {
                            loadDirectoryLocalLabel(filter)
                        }
                    }
                } else {
                    null
                }
                val checked = spamNumberRepository.checkSpam(filter, applyStrangerPolicy = false)
                val localLabel = awaitLocalLabelOrNull(localLabelDeferred)
                val result = spamNumberRepository.currentCommunityResult(checked)
                val communityNormal = result.communityDecision == vip.mystery0.pixel.telo.data.model.CommunityDecision.ALLOW_BY_NORMAL ||
                    result.communityNormalStatus == vip.mystery0.pixel.telo.data.model.CommunityStatus.ACTIVE
                val communitySpam = result.communityStatus == vip.mystery0.pixel.telo.data.model.CommunityStatus.ACTIVE
                val communityLabel = when {
                    communityNormal -> context?.getString(R.string.community_normal_label)
                    communitySpam -> context?.getString(R.string.community_label)
                    else -> null
                }
                val sourceLabel = result.label.takeIf {
                    (result.shouldBlock || result.isIdentityProfile || communityLabel != null) && it.isNotBlank()
                }
                val hit = when {
                    communityNormal -> "community_normal"
                    communitySpam -> "community_spam"
                    result.shouldBlock -> "spam"
                    result.isIdentityProfile -> "identity"
                    localLabel != null -> "local_label"
                    else -> "empty"
                }
                Diagnostics.recordInfo("directory hit=$hit")
                val presentedName = NumberLabelPresentation(
                    localLabel = localLabel,
                    sourceLabel = sourceLabel,
                    communityLabel = communityLabel,
                ).directoryDisplayName()

                // 身份资料放行后仍展示名称；拦截结果即使无标签也必须返回行。
                if (!result.shouldBlock && sourceLabel == null && localLabel == null && communityLabel == null) {
                    Log.i(TAG, "Phone number has no directory label")
                    return@coroutineScope emptyCursor
                }
                val displayName = presentedName ?: if (result.shouldBlock) {
                    result.label
                } else {
                    localLabel.orEmpty()
                }
                if (result.shouldBlock) {
                    Log.i(TAG, "Spam number found")
                } else {
                    Log.i(TAG, "Directory label found")
                }

                val rowId = stablePositiveId(filter)
                val values = mapOf(
                    Data._ID to rowId,
                    Data.MIMETYPE to Phone.CONTENT_ITEM_TYPE,
                    Data.CONTACT_ID to rowId,
                    Contacts._ID to rowId,
                    Contacts.LOOKUP_KEY to "telo:$filter",
                    Contacts.DISPLAY_NAME to displayName,
                    PhoneLookup._ID to rowId,
                    PhoneLookup.DISPLAY_NAME to displayName,
                    PhoneLookup.NUMBER to filter,
                    PhoneLookup.TYPE to Phone.TYPE_CUSTOM,
                    PhoneLookup.LABEL to displayName,
                    Phone.NUMBER to filter,
                    Phone.TYPE to Phone.TYPE_CUSTOM,
                    Phone.LABEL to displayName
                )

                val cursor = MatrixCursor(columns)
                cursor.addProjectionAwareRow(columns, values)
                cursor
            }
        }
    }

    /** 有界等待本地标签，超时返回 null，不进入识别失败路径。 */
    private suspend fun awaitLocalLabelOrNull(deferred: Deferred<String?>?): String? {
        if (deferred == null) return null
        return try {
            withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) {
                deferred.await()
            }
        } catch (exception: CancellationException) {
            throw exception
        } finally {
            if (deferred.isActive) {
                deferred.cancel()
            }
        }
    }

    /** 本地标签查询失败按无标签降级，避免中断 Directory 识别流程。 */
    private suspend fun loadDirectoryLocalLabel(phoneNumber: String): String? {
        return try {
            localNumberLabelRepository.find(phoneNumber)?.label
        } catch (exception: CancellationException) {
            throw exception
        } catch (e: Exception) {
            Diagnostics.recordError("directory local label", e)
            Log.w(TAG, "Local label lookup failed")
            null
        }
    }

    private fun emptyCursor(projection: Array<out String>?): Cursor {
        return MatrixCursor(projection ?: PHONE_COLUMNS)
    }

    private fun MatrixCursor.addProjectionAwareRow(
        columns: Array<out String>,
        values: Map<String, Any?>
    ) {
        addRow(columns.map { values[it] }.toTypedArray())
    }

    private fun stablePositiveId(phoneNumber: String): Long {
        return (phoneNumber.hashCode().toLong() and 0x7fffffffL) + 1L
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
