package vip.mystery0.pixel.telo.data.diagnostics

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import kotlinx.serialization.encodeToString
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import vip.mystery0.pixel.telo.ui.activity.ErrorReportActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/** 只有主进程安装。后台异常交还 Android 处理，禁止打断来电。 */
object AppCrashHandler : Application.ActivityLifecycleCallbacks {
    private val handling = AtomicBoolean()
    private val crashHandled = CountDownLatch(1)
    private var startedActivities = 0
    @Volatile private var foreground = false
    @Volatile internal var backendStatus: () -> String? = { null }

    override fun onActivityStarted(activity: Activity) {
        startedActivities++
        foreground = true
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities--
        if (startedActivities > 0) return
        if (activity.isChangingConfigurations) {
            // 配置重建在同一主线程调度中交接。若替代页没有启动，下一轮立即清除前台标记。
            Handler(Looper.getMainLooper()).post { foreground = startedActivities > 0 }
        } else {
            // 正常退到后台没有宽限期，来电及后台任务不应触发报告页。
            foreground = false
        }
    }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (handling.compareAndSet(false, true)) {
                val wasForeground = foreground
                var launched = false
                try {
                    val (record, stack) = DiagnosticLogStore.describe(error, wasForeground, backendStatus())
                    try {
                        DiagnosticLogStore.writeCrashSync(record, stack)
                    } catch (_: Throwable) {
                        // 存储故障时仍可借助 Intent 中的脱敏堆栈在前台手动上报。
                    }
                    if (wasForeground && foreground) {
                        app.startActivity(Intent(app, ErrorReportActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            putExtra("record", DiagnosticLogStore.json.encodeToString(record))
                            putExtra("stack", stack.take(16000))
                        })
                        launched = true
                    }
                } catch (_: Throwable) {
                    // 崩溃处理本身失败时继续交回系统，避免递归处理。
                } finally {
                    crashHandled.countDown()
                }
                if (launched) {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            } else {
                // 并发次崩溃不能先交给系统杀进程，最多让首个线程处理三秒。
                try {
                    crashHandled.await(3, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    thread.interrupt()
                }
            }
            previous?.uncaughtException(thread, error) ?: Process.killProcess(Process.myPid())
        }
    }
}
