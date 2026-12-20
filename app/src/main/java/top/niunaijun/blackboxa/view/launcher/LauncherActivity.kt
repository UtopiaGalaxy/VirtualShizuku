package top.niunaijun.blackboxa.view.launcher

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.main.WelcomeActivity
import top.niunaijun.blackboxa.view.setting.SettingActivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Pixel style home screen for the BlackBox sandbox.
 *
 * The home screen and the app drawer list the applications installed in the sandbox (all spaces,
 * one icon per app) and start them through BlackBoxCore. The BlackBox settings screen is a normal
 * app icon pinned on the home screen; it opens [SettingActivity] directly. The app manager
 * ([WelcomeActivity] -> main management UI) is reachable from the settings screen, from the
 * long-press menu of the settings icon and from the home screen menu.
 */
class LauncherActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "LauncherActivity"
        private const val GRID_COLUMNS = 4
        private const val HOME_PAGE_SIZE = GRID_COLUMNS * 4
        private const val MAX_HOME_PAGES = 6
        private const val MAX_CUSTOM_HOME_ITEMS = HOME_PAGE_SIZE * MAX_HOME_PAGES
        private const val AUTO_HOME_APPS = HOME_PAGE_SIZE - 1
        private const val DOCK_MAX_ITEMS = 4
        private const val RELOAD_THROTTLE_MS = 800L
        private const val AUTO_MENU_DELAY_MS = 1500L
    }

    private lateinit var homeContainer: LinearLayout
    private lateinit var drawerContainer: LinearLayout
    private lateinit var drawerContent: LinearLayout
    private lateinit var drawerList: RecyclerView
    private lateinit var drawerSearch: EditText
    private lateinit var drawerEmpty: TextView
    private lateinit var homePager: ViewPager2
    private lateinit var homePageIndicator: LinearLayout
    private lateinit var homePagerAdapter: HomePagerAdapter
    private lateinit var dockContainer: LinearLayout
    private lateinit var clockWidget: LinearLayout
    private lateinit var clockTime: TextView
    private lateinit var clockDate: TextView
    private lateinit var searchPill: LinearLayout
    private lateinit var wallpaperView: LauncherWallpaperView

    private lateinit var prefs: LauncherPrefs
    private lateinit var drawerAdapter: DrawerAdapter

    private val sandboxApps = ArrayList<LauncherApp>()
    private val pinnedApps = ArrayList<LauncherApp>()
    private var pendingHomeFocusKey: String? = null

    private var drawerOpen = false
    private var lastLoadedAt = 0L
    private var showUserBadges = false
    private var homeEntrancePlayed = false

    private var dragStartApp: LauncherApp? = null
    private var dragMoved = false
    private var dragAutoMenuShown = false
    private var dragLiftView: View? = null

    private val materialEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val materialEaseOut = PathInterpolator(0f, 0f, 0.2f, 1f)
    private val drawerRiseEase = PathInterpolator(0.16f, 1f, 0.3f, 1f)

    private val autoMenuHandler = Handler(Looper.getMainLooper())

    private val autoMenuRunnable: Runnable = Runnable {
        val app = dragStartApp ?: return@Runnable
        if (dragMoved || dragAutoMenuShown) return@Runnable
        dragAutoMenuShown = true
        dragLiftView?.animate()
                ?.scaleX(1f)
                ?.scaleY(1f)
                ?.alpha(1f)
                ?.translationZ(0f)
                ?.setDuration(180L)
                ?.setInterpolator(materialEaseOut)
                ?.start()
        showAppMenu(app)
    }

    private val clockHandler = Handler(Looper.getMainLooper())

    private val clockTicker = object : Runnable {
        override fun run() {
            updateClock()
            clockHandler.postDelayed(this, 15_000L)
        }
    }

    private val wallpaperPicker =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                wallpaperView.postDelayed({ wallpaperView.reloadWallpaper() }, 300L)
            }

    private val homeGestureDetector by lazy {
        GestureDetector(this, FlingListener { e1, e2, _, velocityY ->
            var handled = false
            if (e1 != null && e2 != null && !drawerOpen) {
                val deltaY = e2.y - e1.y
                if (deltaY < -dp(48) && abs(velocityY) > 180f) {
                    openDrawer()
                    handled = true
                }
            }
            handled
        })
    }

    private val drawerGestureDetector by lazy {
        GestureDetector(this, FlingListener { e1, e2, _, velocityY ->
            var handled = false
            if (e1 != null && e2 != null && drawerOpen) {
                val deltaY = e2.y - e1.y
                if (deltaY > dp(48) && abs(velocityY) > 180f &&
                                !drawerList.canScrollVertically(-1)) {
                    closeDrawer()
                    handled = true
                }
            }
            handled
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ensureUnlocked()) return
        configureWindow()
        setContentView(R.layout.activity_launcher)
        bindViews()
        prefs = LauncherPrefs(this)
        setUpDrawer()
        setUpHome()
        applyWindowInsets()
        updateClock()
        animateLauncherChrome()
        updateTaskDescription()
    }

    override fun onResume() {
        super.onResume()
        if (!ensureUnlocked()) return
        SandboxSessionNotifier.cancel(this)
        updateClock()
        val now = SystemClock.elapsedRealtime()
        if (now - lastLoadedAt > RELOAD_THROTTLE_MS) {
            loadApps()
        }
    }

    private fun ensureUnlocked(): Boolean {
        if (isFinishing) return false
        if (top.niunaijun.blackboxa.util.AppLockManager.isEnabled(this)
                && !top.niunaijun.blackboxa.util.AppLockManager.isUnlocked()) {
            startActivity(Intent(this,
                    top.niunaijun.blackboxa.view.lock.LockActivity::class.java))
            finish()
            return false
        }
        return true
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        closeDrawer()
        updateClock()
    }

    override fun onStart() {
        super.onStart()
        clockHandler.removeCallbacks(clockTicker)
        clockHandler.post(clockTicker)
    }

    override fun onStop() {
        clockHandler.removeCallbacks(clockTicker)
        autoMenuHandler.removeCallbacks(autoMenuRunnable)
        super.onStop()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        homeGestureDetector.onTouchEvent(ev)
        if (drawerOpen) {
            drawerGestureDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (drawerOpen) {
            closeDrawer()
            return
        }
        // A launcher must not close on back while it is the home app.
        if (isCurrentDefaultHome()) return
        super.onBackPressed()
    }

    private fun animateLauncherChrome() {
        clockWidget.alpha = 0f
        clockWidget.translationY = -dp(14).toFloat()
        clockWidget.scaleX = 0.94f
        clockWidget.scaleY = 0.94f
        searchPill.alpha = 0f
        searchPill.translationY = dp(18).toFloat()
        searchPill.scaleX = 0.94f
        searchPill.scaleY = 0.94f

        window.decorView.post {
            clockWidget.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(420L)
                    .setInterpolator(materialEaseOut)
                    .withLayer()
                    .start()
            searchPill.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(90L)
                    .setDuration(360L)
                    .setInterpolator(materialEaseOut)
                    .withLayer()
                    .start()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Setup
    // ---------------------------------------------------------------------------------------

    private fun configureWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun bindViews() {
        homeContainer = findViewById(R.id.homeContainer)
        drawerContainer = findViewById(R.id.drawerContainer)
        drawerContent = findViewById(R.id.drawerContent)
        drawerList = findViewById(R.id.drawerList)
        drawerSearch = findViewById(R.id.drawerSearch)
        drawerEmpty = findViewById(R.id.drawerEmpty)
        homePager = findViewById(R.id.homePager)
        homePageIndicator = findViewById(R.id.homePageIndicator)
        dockContainer = findViewById(R.id.dockContainer)
        clockWidget = findViewById(R.id.clockWidget)
        clockTime = findViewById(R.id.clockTime)
        clockDate = findViewById(R.id.clockDate)
        searchPill = findViewById(R.id.searchPill)
        wallpaperView = findViewById(R.id.launcherWallpaper)
    }

    private fun setUpDrawer() {
        drawerAdapter = DrawerAdapter(
                onClick = { launchApp(it) },
                onLongClick = { showAppMenu(it) }
        )
        drawerAdapter.iconSizePx = dp(52)
        drawerList.layoutManager = GridLayoutManager(this, GRID_COLUMNS)
        drawerList.adapter = drawerAdapter
        drawerList.itemAnimator = null

        drawerSearch.doAfterTextChanged { applyFilter() }
        drawerSearch.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }

        searchPill.setOnClickListener { openDrawer(focusSearch = true) }
        clockWidget.setOnClickListener { openClock() }
        homeContainer.setOnLongClickListener {
            showHomeMenu()
            true
        }
    }

    private fun setUpHome() {
        homeContainer.isLongClickable = true
        homePagerAdapter = HomePagerAdapter()
        homePager.adapter = homePagerAdapter
        homePager.offscreenPageLimit = 1
        homePager.setPageTransformer { page, position ->
            val distance = abs(position).coerceIn(0f, 1f)
            page.alpha = 1f - distance * 0.25f
            val scale = 1f - distance * 0.06f
            page.scaleX = scale
            page.scaleY = scale
        }
        homePager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updatePageIndicator(position)
            }
        })
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(homeContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top + dp(6), 0, bars.bottom + dp(6))
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(drawerContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            drawerContent.setPadding(0, bars.top, 0, max(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(homeContainer)
        ViewCompat.requestApplyInsets(drawerContainer)
    }

    // ---------------------------------------------------------------------------------------
    // Data
    // ---------------------------------------------------------------------------------------

    private data class LoadResult(
            val apps: List<LauncherApp>,
            val pinned: List<LauncherApp>,
            val dock: List<LauncherApp>,
            val showUserBadges: Boolean
    )

    private fun loadApps() {
        lastLoadedAt = SystemClock.elapsedRealtime()
        lifecycleScope.launch {
            try {
                loadAppsInternal()
            } catch (t: Throwable) {
                Log.e(TAG, "Unable to load sandbox apps: ${t.message}")
            }
        }
    }

    private suspend fun loadAppsInternal() {
        val result = withContext(Dispatchers.IO) {
            val apps = SandboxAppRepository.loadApps(applicationContext)
            val settings = SandboxAppRepository.settingsApp(applicationContext)

            val pinned = if (prefs.isCustomized()) {
                val byKey = HashMap<String, LauncherApp>(apps.size)
                apps.forEach { byKey[it.key] = it }
                val resolved = ArrayList<LauncherApp>()
                resolved.add(settings)
                val stored = prefs.pinnedKeys()
                stored.forEach { key -> byKey[key]?.let { resolved.add(it) } }
                // Drop entries whose app was uninstalled.
                if (resolved.size - 1 != stored.size) {
                    prefs.savePinned(resolved.drop(1).map { it.key })
                }
                resolved
            } else {
                val resolved = ArrayList<LauncherApp>()
                resolved.add(settings)
                apps.take(AUTO_HOME_APPS).forEach { resolved.add(it) }
                resolved
            }

            // Icons for everything that is visible without opening the drawer.
            val pinnedKeys = pinned.map { it.key }.toSet()
            val dock = apps.filterNot { it.key in pinnedKeys }.take(DOCK_MAX_ITEMS)
            val iconSize = dp(56)
            AppIconLoader.preload(applicationContext, pinned + dock, iconSize)
            val showBadges = apps.map { it.userId }.distinct().size > 1

            LoadResult(apps, pinned, dock, showBadges)
        }

        sandboxApps.clear()
        sandboxApps.addAll(result.apps)
        pinnedApps.clear()
        pinnedApps.addAll(result.pinned)
        showUserBadges = result.showUserBadges

        buildHomeGrid()
        buildDock(result.dock)
        homeEntrancePlayed = true
        drawerAdapter.showUserBadges = showUserBadges
        drawerAdapter.submit(sandboxApps, drawerSearch.text?.toString().orEmpty())
        updateEmptyState()
    }

    // ---------------------------------------------------------------------------------------
    // Home
    // ---------------------------------------------------------------------------------------

    private fun buildHomeGrid() {
        if (!::homePagerAdapter.isInitialized) return
        val pageCount = max(1, (pinnedApps.size + HOME_PAGE_SIZE - 1) / HOME_PAGE_SIZE)
        homePagerAdapter.submit(pinnedApps, !homeEntrancePlayed)
        if (homePager.currentItem >= pageCount) {
            homePager.setCurrentItem(pageCount - 1, false)
        }
        rebuildPageIndicator(pageCount, homePager.currentItem)

        val focusKey = pendingHomeFocusKey
        pendingHomeFocusKey = null
        if (focusKey != null) {
            val index = pinnedApps.indexOfFirst { it.key == focusKey }
            if (index >= 0) {
                val targetPage = index / HOME_PAGE_SIZE
                homePager.post {
                    if (homePager.currentItem != targetPage) {
                        homePager.setCurrentItem(targetPage, true)
                    }
                }
            }
        }
    }

    private fun persistHomeOrder() {
        if (!::prefs.isInitialized) return
        val keys = pinnedApps.filterNot { it.isSettings }.map { it.key }
        val stored = prefs.pinnedKeys()
        if (stored != keys || !prefs.isCustomized()) prefs.savePinned(keys)
    }

    private fun rebuildPageIndicator(pageCount: Int, selected: Int) {
        if (!::homePageIndicator.isInitialized) return
        if (pageCount <= 1) {
            homePageIndicator.removeAllViews()
            homePageIndicator.visibility = View.GONE
            return
        }
        homePageIndicator.visibility = View.VISIBLE
        while (homePageIndicator.childCount > pageCount) {
            homePageIndicator.removeViewAt(homePageIndicator.childCount - 1)
        }
        while (homePageIndicator.childCount < pageCount) {
            val dot = View(this)
            dot.layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            homePageIndicator.addView(dot)
        }
        updatePageIndicator(selected)
    }

    private fun updatePageIndicator(selected: Int) {
        if (!::homePageIndicator.isInitialized) return
        if (homePageIndicator.visibility != View.VISIBLE) return
        val activeColor = MaterialColors.getColor(homePageIndicator,
                com.google.android.material.R.attr.colorOnSurface)
        val inactiveColor = MaterialColors.getColor(homePageIndicator,
                com.google.android.material.R.attr.colorOnSurfaceVariant)
        for (i in 0 until homePageIndicator.childCount) {
            val dot = homePageIndicator.getChildAt(i)
            val lp = dot.layoutParams as LinearLayout.LayoutParams
            val targetWidth = dp(if (i == selected) 20 else 8)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(if (i == selected) activeColor else inactiveColor)
            }
            dot.animate().cancel()
            dot.animate()
                    .alpha(if (i == selected) 1f else 0.55f)
                    .setDuration(180L)
                    .setInterpolator(materialEaseOut)
                    .start()
            if (lp.width != targetWidth) {
                ValueAnimator.ofInt(lp.width.coerceAtLeast(1), targetWidth).apply {
                    duration = 200L
                    interpolator = materialEase
                    addUpdateListener { animator ->
                        lp.width = animator.animatedValue as Int
                        dot.layoutParams = lp
                    }
                    start()
                }
            }
        }
    }

    private inner class HomePagerAdapter :
            RecyclerView.Adapter<HomePagerAdapter.PageHolder>() {

        private var pages: MutableList<MutableList<LauncherApp>> = mutableListOf(mutableListOf())
        private var playEntrance = false

        inner class PageHolder(val recyclerView: RecyclerView) :
                RecyclerView.ViewHolder(recyclerView) {
            val adapter = HomePageAdapter()
            var pageIndex = 0

            init {
                recyclerView.layoutManager = GridLayoutManager(this@LauncherActivity, GRID_COLUMNS)
                recyclerView.itemAnimator = DefaultItemAnimator().apply {
                    moveDuration = 240L
                    addDuration = 220L
                    removeDuration = 180L
                    changeDuration = 220L
                    supportsChangeAnimations = false
                }
                recyclerView.clipToPadding = false
                recyclerView.isNestedScrollingEnabled = false
                recyclerView.overScrollMode = View.OVER_SCROLL_NEVER
                recyclerView.setPadding(dp(6), 0, dp(6), 0)
                recyclerView.adapter = adapter
                recyclerView.setOnLongClickListener {
                    showHomeMenu()
                    true
                }
                ItemTouchHelper(HomeDragCallback(this)).attachToRecyclerView(recyclerView)
            }
        }

        fun submit(apps: List<LauncherApp>, animate: Boolean) {
            pages = apps.chunked(HOME_PAGE_SIZE)
                    .map { it.toMutableList() }
                    .toMutableList()
                    .ifEmpty { mutableListOf(mutableListOf()) }
            playEntrance = animate
            notifyDataSetChanged()
        }

        fun pageCount(): Int = pages.size

        override fun onCreateViewHolder(parent: android.view.ViewGroup,
                                        viewType: Int): PageHolder {
            val recyclerView = RecyclerView(parent.context).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            }
            return PageHolder(recyclerView)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.pageIndex = position
            holder.adapter.submit(pages[position], playEntrance)
        }

        override fun getItemCount(): Int = pages.size
    }

    private inner class HomePageAdapter :
            RecyclerView.Adapter<HomePageAdapter.Holder>() {

        private var items: MutableList<LauncherApp> = mutableListOf()
        private var playEntrance = false

        inner class Holder(val root: View) : RecyclerView.ViewHolder(root) {
            val icon: ImageView = root.findViewById(R.id.appIcon)
            val name: TextView = root.findViewById(R.id.appName)
            val badge: TextView = root.findViewById(R.id.userBadge)

            fun app(): LauncherApp? = items.getOrNull(bindingAdapterPosition)
        }

        fun submit(apps: MutableList<LauncherApp>, animate: Boolean) {
            items = apps
            playEntrance = animate
            notifyDataSetChanged()
        }

        fun moveItem(from: Int, to: Int) {
            if (from !in items.indices || to !in items.indices) return
            java.util.Collections.swap(items, from, to)
            notifyItemMoved(from, to)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup,
                                        viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_home_app, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = items[position]
            holder.name.text = app.label
            holder.icon.setImageBitmap(AppIconLoader.loadSync(
                    this@LauncherActivity, app, dp(56)))
            LauncherUserBadge.bind(holder.badge, app.userId, showUserBadges)
            if (playEntrance) {
                holder.root.alpha = 0f
                holder.root.translationY = dp(14).toFloat()
                holder.root.scaleX = 0.86f
                holder.root.scaleY = 0.86f
                holder.root.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setStartDelay((position * 22).toLong())
                        .setDuration(300L)
                        .setInterpolator(materialEaseOut)
                        .withLayer()
                        .start()
            } else if (holder.root !== dragLiftView) {
                holder.root.animate().cancel()
                holder.root.alpha = 1f
                holder.root.translationY = 0f
                holder.root.scaleX = 1f
                holder.root.scaleY = 1f
            }
            holder.root.setOnClickListener {
                launchApp(holder.app() ?: app)
            }
        }
    }

    private inner class HomeDragCallback(
            private val pageHolder: HomePagerAdapter.PageHolder
    ) : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                    ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {

        override fun onMove(recyclerView: RecyclerView,
                            viewHolder: RecyclerView.ViewHolder,
                            target: RecyclerView.ViewHolder): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            val start = pageHolder.pageIndex * HOME_PAGE_SIZE
            val globalFrom = start + from
            val globalTo = start + to
            if (globalFrom >= pinnedApps.size || globalTo >= pinnedApps.size) return false
            // Keep the PixelBox settings entry pinned at the first position.
            if (pinnedApps.firstOrNull()?.isSettings == true
                    && (globalFrom == 0 || globalTo == 0)) {
                return false
            }
            dragMoved = true
            autoMenuHandler.removeCallbacks(autoMenuRunnable)
            java.util.Collections.swap(pinnedApps, globalFrom, globalTo)
            pageHolder.adapter.moveItem(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun isLongPressDragEnabled(): Boolean = true

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?,
                                       actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
            val holder = viewHolder as? HomePageAdapter.Holder ?: return
            val app = holder.app() ?: return
            dragStartApp = app
            dragMoved = false
            dragAutoMenuShown = false
            autoMenuHandler.removeCallbacks(autoMenuRunnable)
            autoMenuHandler.postDelayed(autoMenuRunnable, AUTO_MENU_DELAY_MS)
            dragLiftView = holder.root
            homePager.isUserInputEnabled = false
            holder.root.animate().cancel()
            holder.root.animate()
                    .scaleX(1.08f)
                    .scaleY(1.08f)
                    .alpha(0.92f)
                    .translationZ(dp(10).toFloat())
                    .setDuration(140L)
                    .setInterpolator(materialEaseOut)
                    .withLayer()
                    .start()
            holder.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        override fun clearView(recyclerView: RecyclerView,
                               viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            autoMenuHandler.removeCallbacks(autoMenuRunnable)
            dragLiftView = null
            homePager.isUserInputEnabled = true
            (viewHolder as? HomePageAdapter.Holder)?.let { holder ->
                holder.root.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .translationZ(0f)
                        .setDuration(220L)
                        .setInterpolator(OvershootInterpolator(1.1f))
                        .start()
            }
            persistHomeOrder()
            val pendingMenu = dragStartApp
            val moved = dragMoved
            val autoShown = dragAutoMenuShown
            dragStartApp = null
            dragMoved = false
            dragAutoMenuShown = false
            if (pendingMenu != null && !moved && !autoShown) {
                recyclerView.post { showAppMenu(pendingMenu) }
            }
        }
    }

    private fun buildDock(dockApps: List<LauncherApp>) {
        dockContainer.removeAllViews()
        if (dockApps.isEmpty()) {
            dockContainer.visibility = View.GONE
            return
        }
        dockContainer.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)
        val iconSize = dp(56)
        for ((index, app) in dockApps.withIndex()) {
            val item = inflater.inflate(R.layout.item_dock_app, dockContainer, false)
            val icon = item.findViewById<ImageView>(R.id.appIcon)
            val badge = item.findViewById<TextView>(R.id.userBadge)
            icon.setImageBitmap(AppIconLoader.loadSync(this, app, iconSize))
            LauncherUserBadge.bind(badge, app.userId, showUserBadges)
            item.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
            )
            item.setOnClickListener { launchApp(app) }
            item.setOnLongClickListener {
                showAppMenu(app)
                true
            }
            dockContainer.addView(item)
            if (!homeEntrancePlayed) {
                item.alpha = 0f
                item.translationY = dp(10).toFloat()
                item.scaleX = 0.72f
                item.scaleY = 0.72f
                item.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setStartDelay(110L + index * 35L)
                        .setDuration(320L)
                        .setInterpolator(OvershootInterpolator(0.8f))
                        .withLayer()
                        .start()
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Drawer
    // ---------------------------------------------------------------------------------------

    private fun openDrawer(focusSearch: Boolean = false) {
        if (drawerOpen) {
            if (focusSearch) focusSearchField()
            return
        }
        drawerOpen = true
        drawerContainer.animate().cancel()
        drawerContent.animate().cancel()
        drawerContainer.visibility = View.VISIBLE
        drawerContainer.alpha = 0f
        drawerContainer.translationY = dp(96).toFloat()
        drawerContent.alpha = 0f
        drawerContent.translationY = dp(20).toFloat()
        ViewCompat.requestApplyInsets(drawerContainer)
        drawerContainer.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(480L)
                .setInterpolator(drawerRiseEase)
                .withLayer()
                .start()
        drawerContent.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(70L)
                .setDuration(360L)
                .setInterpolator(materialEaseOut)
                .start()
        homeContainer.animate().cancel()
        homeContainer.animate()
                .scaleX(0.93f)
                .scaleY(0.93f)
                .alpha(0.24f)
                .translationY(-dp(10).toFloat())
                .setDuration(420L)
                .setInterpolator(materialEaseOut)
                .withLayer()
                .start()
        if (focusSearch) {
            focusSearchField()
        }
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        hideKeyboard()
        drawerSearch.setText("")
        drawerContainer.animate().cancel()
        drawerContent.animate().cancel()
        drawerContainer.animate()
                .alpha(0f)
                .translationY(dp(72).toFloat())
                .setDuration(280L)
                .setInterpolator(materialEase)
                .withEndAction {
                    // Ignore the end action if the drawer was reopened meanwhile.
                    if (!drawerOpen) {
                        drawerContainer.visibility = View.GONE
                        drawerContainer.alpha = 1f
                        drawerContainer.translationY = 0f
                    }
                }
                .start()
        drawerContent.animate()
                .alpha(0f)
                .translationY(dp(12).toFloat())
                .setDuration(180L)
                .setInterpolator(materialEase)
                .start()
        homeContainer.animate().cancel()
        homeContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .translationY(0f)
                .setDuration(320L)
                .setInterpolator(materialEaseOut)
                .start()
    }

    private fun hideDrawerImmediately() {
        if (!drawerOpen) return
        drawerOpen = false
        hideKeyboard()
        drawerSearch.setText("")
        drawerContainer.animate().cancel()
        drawerContainer.alpha = 1f
        drawerContainer.translationY = 0f
        drawerContainer.visibility = View.GONE
        drawerContent.animate().cancel()
        drawerContent.alpha = 1f
        drawerContent.translationY = 0f
        homeContainer.animate().cancel()
        homeContainer.scaleX = 1f
        homeContainer.scaleY = 1f
        homeContainer.alpha = 1f
        homeContainer.translationY = 0f
    }

    private fun focusSearchField() {
        drawerSearch.post {
            drawerSearch.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(drawerSearch, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(drawerSearch.windowToken, 0)
            drawerSearch.clearFocus()
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to hide keyboard: ${t.message}")
        }
    }

    private fun applyFilter() {
        if (!::drawerAdapter.isInitialized) return
        drawerAdapter.applyQuery(drawerSearch.text?.toString().orEmpty())
        updateEmptyState()
    }

    private fun updateEmptyState() {
        if (!::drawerEmpty.isInitialized) return
        when {
            sandboxApps.isEmpty() -> {
                drawerEmpty.setText(R.string.launcher_empty_sandbox)
                drawerEmpty.visibility = View.VISIBLE
            }
            drawerAdapter.visibleCount == 0 -> {
                drawerEmpty.setText(R.string.launcher_no_apps)
                drawerEmpty.visibility = View.VISIBLE
            }
            else -> {
                drawerEmpty.visibility = View.GONE
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------------------------

    private fun launchApp(app: LauncherApp) {
        hideDrawerImmediately()
        if (app.isSettings) {
            openSettings()
            return
        }
        // A dedicated loading page stays in front until the sandbox app takes over.
        val icon = AppIconLoader.loadSync(this, app, dp(72))
        try {
            LaunchLoadingActivity.start(this, app, icon)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to open the loading page: ${t.message}")
            toast(getString(R.string.launcher_start_failed, app.label))
        }
    }

    private fun openSettings() {
        try {
            SettingActivity.start(this)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to open settings: ${t.message}")
            toast(getString(R.string.launcher_start_failed, getString(R.string.launcher_settings_label)))
        }
    }

    private fun openAppManager() {
        try {
            startActivity(Intent(this, WelcomeActivity::class.java))
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to open the app manager: ${t.message}")
            toast(getString(R.string.launcher_start_failed, getString(R.string.launcher_app_manager)))
        }
    }

    private fun openClock() {
        try {
            startActivity(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
        } catch (t: Throwable) {
            Log.w(TAG, "No clock app: ${t.message}")
            toast(getString(R.string.launcher_start_failed, getString(R.string.launcher_clock_label)))
        }
    }

    private fun showHomeMenu() {
        val actions = ArrayList<SheetAction>()
        actions.add(SheetAction(R.drawable.ic_launcher_action_apps,
                getString(R.string.launcher_open_drawer)) { openDrawer() })
        actions.add(SheetAction(R.drawable.ic_launcher_action_settings,
                getString(R.string.launcher_app_manager)) { openAppManager() })
        actions.add(SheetAction(R.drawable.ic_launcher_action_wallpaper,
                getString(R.string.launcher_change_wallpaper)) { changeWallpaper() })
        actions.add(SheetAction(R.drawable.ic_launcher_action_sort_alpha,
                getString(R.string.launcher_sort_alphabetical)) { sortHomeApps() })
        val icon = AppIconLoader.loadSync(
                this, SandboxAppRepository.settingsApp(this), dp(52))
        showActionSheet(
                title = getString(R.string.launcher_home_menu_title),
                subtitle = getString(R.string.launcher_settings_label),
                icon = icon,
                actions = actions
        )
    }

    private fun sortHomeApps() {
        val settings = pinnedApps.firstOrNull { it.isSettings }
        val sorted = SandboxAppRepository.sorted(pinnedApps.filterNot { it.isSettings })
        pinnedApps.clear()
        if (settings != null) pinnedApps.add(settings)
        pinnedApps.addAll(sorted)
        persistHomeOrder()
        buildHomeGrid()
        toast(getString(R.string.launcher_sort_applied))
    }

    private fun changeWallpaper() {
        try {
            wallpaperPicker.launch(Intent(Intent.ACTION_SET_WALLPAPER))
        } catch (t: Throwable) {
            Log.w(TAG, "No wallpaper picker: ${t.message}")
            toast(getString(R.string.launcher_wallpaper_failed))
        }
    }

    private fun showAppMenu(app: LauncherApp) {
        val actions = ArrayList<SheetAction>()

        if (app.isSettings) {
            actions.add(SheetAction(R.drawable.ic_launcher_action_settings,
                    getString(R.string.launcher_open_settings)) { openSettings() })
            actions.add(SheetAction(R.drawable.ic_launcher_action_apps,
                    getString(R.string.launcher_app_manager)) { openAppManager() })
        } else {
            actions.add(SheetAction(R.drawable.ic_launcher_action_open,
                    getString(R.string.launcher_open)) { launchApp(app) })

            val pinned = pinnedApps.any { it.key == app.key }
            if (pinned) {
                actions.add(SheetAction(R.drawable.ic_launcher_action_home_remove,
                        getString(R.string.launcher_remove_from_home)) { removeFromHome(app) })
            } else {
                actions.add(SheetAction(R.drawable.ic_launcher_action_home,
                        getString(R.string.launcher_add_to_home)) { addToHome(app) })
            }

            actions.add(SheetAction(R.drawable.ic_launcher_action_uninstall,
                    getString(R.string.launcher_uninstall), destructive = true) {
                confirmUninstall(app)
            })
        }

        val subtitle = if (app.isSettings) {
            getString(R.string.launcher_settings_label)
        } else if (showUserBadges) {
            app.packageName + " · " + getString(R.string.launcher_space, app.userId)
        } else {
            app.packageName
        }
        showActionSheet(
                title = app.label,
                subtitle = subtitle,
                icon = AppIconLoader.loadSync(this, app, dp(52)),
                actions = actions
        )
    }

    private data class SheetAction(
            val iconRes: Int,
            val title: String,
            val destructive: Boolean = false,
            val onClick: () -> Unit
    )

    private fun showActionSheet(
            title: String,
            subtitle: String?,
            icon: Bitmap?,
            actions: List<SheetAction>
    ) {
        val dialog = BottomSheetDialog(this)
        val sheet = layoutInflater.inflate(R.layout.dialog_launcher_app_sheet, null)
        val iconView = sheet.findViewById<ImageView>(R.id.sheetIcon)
        if (icon != null) {
            iconView.setImageBitmap(icon)
        } else {
            iconView.visibility = View.GONE
        }
        sheet.findViewById<TextView>(R.id.sheetTitle).text = title
        val subtitleView = sheet.findViewById<TextView>(R.id.sheetSubtitle)
        if (subtitle.isNullOrEmpty()) {
            subtitleView.visibility = View.GONE
        } else {
            subtitleView.text = subtitle
        }

        val normalTint = ColorStateList.valueOf(
                MaterialColors.getColor(sheet,
                        com.google.android.material.R.attr.colorOnSurfaceVariant))
        val errorColor = MaterialColors.getColor(sheet,
                com.google.android.material.R.attr.colorError)
        val actionsView = sheet.findViewById<LinearLayout>(R.id.sheetActions)
        for (action in actions) {
            val row = layoutInflater.inflate(
                    R.layout.item_launcher_sheet_action, actionsView, false)
            val actionIcon = row.findViewById<ImageView>(R.id.actionIcon)
            actionIcon.setImageResource(action.iconRes)
            actionIcon.imageTintList = if (action.destructive) {
                ColorStateList.valueOf(errorColor)
            } else {
                normalTint
            }
            val actionTitle = row.findViewById<TextView>(R.id.actionTitle)
            actionTitle.text = action.title
            if (action.destructive) actionTitle.setTextColor(errorColor)
            row.setOnClickListener {
                dialog.dismiss()
                action.onClick()
            }
            actionsView.addView(row)
        }

        dialog.setContentView(sheet)
        dialog.behavior.isDraggable = true
        dialog.behavior.skipCollapsed = true
        dialog.setOnShowListener {
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.show()
    }

    private fun addToHome(app: LauncherApp) {
        if (pinnedApps.any { it.key == app.key }) {
            toast(getString(R.string.launcher_already_on_home))
            return
        }
        if (pinnedApps.size >= MAX_CUSTOM_HOME_ITEMS) {
            toast(getString(R.string.launcher_home_full))
            return
        }
        val keys = pinnedApps.filterNot { it.isSettings }.map { it.key }.toMutableList()
        keys.add(app.key)
        prefs.savePinned(keys)
        pendingHomeFocusKey = app.key
        loadApps()
        toast(getString(R.string.launcher_added_to_home, app.label))
    }

    private fun removeFromHome(app: LauncherApp) {
        val keys = pinnedApps.filterNot { it.isSettings }.map { it.key }.filterNot { it == app.key }
        prefs.savePinned(keys)
        loadApps()
        toast(getString(R.string.launcher_removed_from_home))
    }

    private fun confirmUninstall(app: LauncherApp) {
        MaterialAlertDialogBuilder(this)
                .setTitle(app.label)
                .setMessage(getString(R.string.launcher_uninstall_message, app.label))
                .setPositiveButton(R.string.launcher_uninstall) { _, _ -> uninstallApp(app) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun uninstallApp(app: LauncherApp) {
        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) {
                try {
                    BlackBoxCore.get().uninstallPackageAsUser(app.packageName, app.userId)
                    true
                } catch (t: Throwable) {
                    Log.w(TAG, "Unable to uninstall ${app.packageName}: ${t.message}")
                    false
                }
            }
            if (removed) {
                toast(getString(R.string.launcher_uninstalled, app.label))
                loadApps()
            } else {
                toast(getString(R.string.launcher_uninstall_failed, app.label))
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Clock / system
    // ---------------------------------------------------------------------------------------

    private fun updateClock() {
        if (!::clockTime.isInitialized) return
        try {
            val now = Calendar.getInstance()
            val locale = Locale.getDefault()
            val timePattern =
                    if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm"
            clockTime.text = SimpleDateFormat(timePattern, locale).format(now.time)

            val datePattern = android.text.format.DateFormat
                    .getBestDateTimePattern(locale, "MMMdEEE")
            clockDate.text = SimpleDateFormat(datePattern, locale).format(now.time)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to update clock: ${t.message}")
        }
    }

    private fun isCurrentDefaultHome(): Boolean {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val info = packageManager.resolveActivity(
                    homeIntent,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )
            info?.activityInfo?.packageName == packageName
        } catch (t: Throwable) {
            false
        }
    }

    private fun updateTaskDescription() {
        try {
            setTaskDescription(
                    ActivityManager.TaskDescription(getString(R.string.launcher_task_label))
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to set the task description: ${t.message}")
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to show toast: ${t.message}")
        }
    }

    /**
     * Minimal gesture listener. Only flings matter here; implementing [GestureDetector.OnGestureListener]
     * directly keeps the class independent of the platform convenience subclass.
     */
    private class FlingListener(
            private val onFlingAction: (MotionEvent?, MotionEvent?, Float, Float) -> Boolean
    ) : GestureDetector.OnGestureListener {

        override fun onDown(e: MotionEvent): Boolean = false

        override fun onShowPress(e: MotionEvent) = Unit

        override fun onSingleTapUp(e: MotionEvent): Boolean = false

        override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
        ): Boolean = false

        override fun onLongPress(e: MotionEvent) = Unit

        override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
        ): Boolean = onFlingAction(e1, e2, velocityX, velocityY)
    }
}
