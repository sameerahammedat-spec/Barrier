package com.rushgames.barrier.service

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen, touch-consuming restriction surface for UsageStats enforcement.
 *
 * Unlike starting an Activity from a background service, TYPE_APPLICATION_OVERLAY
 * is explicitly user-authorized through Android's "Display over other apps" setting.
 * The window exists only while a blocked app is the current foreground app.
 */
class AppBlockOverlay(context: Context) {
    private val appContext = context.applicationContext
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    @Volatile private var rootView: View? = null

    val isShowing: Boolean
        get() = rootView?.isAttachedToWindow == true

    fun show(appName: String, reason: String, blockedPackage: String): Boolean {
        if (!Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Overlay permission unavailable; cannot show block for $blockedPackage")
            return false
        }

        val existing = rootView
        if (existing != null && existing.isAttachedToWindow) {
            updateText(existing, appName, reason)
            return true
        }

        // OEM/system UI can detach an application-overlay window without the
        // service being recreated. Do not keep a stale View reference: rebuild it.
        if (existing != null) {
            Log.w(TAG, "Previous restriction overlay was detached; rebuilding it")
            rootView = null
        }

        val root = createView(appName, reason)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setTitle("Barrier app restriction")
        }

        return try {
            windowManager.addView(root, params)
            rootView = root
            if (!root.isAttachedToWindow) {
                Log.e(TAG, "WindowManager.addView returned but restriction overlay is not attached")
                rootView = null
                runCatching { windowManager.removeViewImmediate(root) }
                false
            } else {
                Log.i(TAG, "Restriction overlay attached for $blockedPackage")
                true
            }
        } catch (cause: WindowManager.BadTokenException) {
            rootView = null
            Log.e(TAG, "WindowManager rejected restriction overlay for $blockedPackage", cause)
            false
        } catch (cause: SecurityException) {
            rootView = null
            Log.e(TAG, "Overlay permission/security rejected restriction for $blockedPackage", cause)
            false
        } catch (cause: RuntimeException) {
            rootView = null
            Log.e(TAG, "Unexpected error attaching restriction overlay for $blockedPackage", cause)
            false
        }
    }

    fun dismiss() {
        val view = rootView ?: return
        rootView = null
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { Log.w(TAG, "Could not remove restriction overlay cleanly", it) }
    }

    private fun createView(appName: String, reason: String): View {
        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(Color.rgb(15, 23, 42))
            isClickable = true
            isFocusable = false
            setOnTouchListener { _, _ -> true }
        }

        val title = TextView(appContext).apply {
            text = "BARRIER"
            setTextColor(Color.rgb(16, 185, 129))
            textSize = 14f
            letterSpacing = 0.18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title, matchWrap())

        val heading = TextView(appContext).apply {
            text = "$appName is Restricted"
            setTextColor(Color.WHITE)
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(12))
        }
        root.addView(heading, matchWrap())

        val reasonView = TextView(appContext).apply {
            text = reason
            setTextColor(Color.rgb(226, 232, 240))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(30, 41, 59), dp(14).toFloat())
        }
        root.addView(reasonView, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val message = TextView(appContext).apply {
            text = "This app is blocked by your active focus session."
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(28), dp(8), dp(28))
        }
        root.addView(message, matchWrap())

        val home = Button(appContext).apply {
            text = "Return to Home"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(16, 185, 129), dp(14).toFloat())
            setOnClickListener {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                dismiss()
            }
        }
        root.addView(home, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply { topMargin = dp(20) })

        return root
    }

    private fun updateText(view: View, appName: String, reason: String) {
        val layout = view as? LinearLayout ?: return
        (layout.getChildAt(1) as? TextView)?.text = "$appName is Restricted"
        (layout.getChildAt(2) as? TextView)?.text = reason
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "AppBlockOverlay"
    }
}
