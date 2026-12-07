package com.junkfood.seal

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.junkfood.seal.ui.common.LocalDarkTheme
import com.junkfood.seal.ui.common.SettingsProvider
import com.junkfood.seal.ui.page.downloadv2.configure.Config
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialog
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel.Action
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.junkfood.seal.ui.page.downloadv2.configure.FormatPage
import com.junkfood.seal.ui.page.downloadv2.configure.PlaylistSelectionPage
import com.junkfood.seal.ui.theme.SealTheme
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.matchUrlFromSharedText
import com.junkfood.seal.util.setLanguage
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.android.ext.android.get
import org.koin.androidx.viewmodel.ext.android.getViewModel

private const val TAG = "QuickDownloadActivity"

class QuickDownloadActivity : ComponentActivity() {
    companion object {
        const val EXTRA_MODE = "ytget_mode"
        const val MODE_VIDEO = "video"
        const val MODE_AUDIO = "audio"
        // 다른 앱(방송 도우미)이 저장할 하위 폴더를 정해 보낼 때 쓰는 이름
        const val EXTRA_SUBDIR = "ytget_subdir"
        // 검색 화면 전용: 받기 전에 화질 목록을 띄울지 (처음엔 꺼짐)
        const val ASK_FORMAT_KEY = "ytget_ask_format"
    }

    private var sharedUrlCached: String = ""

    private fun Intent.getSharedURL(): String? {
        val intent = this

        return when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.dataString
            }

            Intent.ACTION_SEND -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedContent ->
                    intent.removeExtra(Intent.EXTRA_TEXT)
                    matchUrlFromSharedText(sharedContent)
                }
            }

            else -> {
                null
            }
        }
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getSharedURL()?.let { sharedUrlCached = it }

        if (sharedUrlCached.isEmpty()) {
            finish()
            return
        }

        App.startService()

        // 다른 앱(방송 도우미)이 영상/음원을 정해서 보낸 경우: 창(오버레이)을 만들지 않고 곧바로 받기 목록에 넣고 닫음
        // — 여러 곡을 연달아 보낼 때 창을 매번 띄우면 휴대폰이 버벅이거나 멈출 수 있어서
        val earlyMode = intent.getStringExtra(EXTRA_MODE)
        if (earlyMode != null && !com.tencent.mmkv.MMKV.defaultMMKV().decodeBool(ASK_FORMAT_KEY, false)) {
            val audio = earlyMode == MODE_AUDIO
            val prefs =
                DownloadUtil.DownloadPreferences.createFromPreferences()
                    .copy(extractAudio = audio, subFolder = intent.getStringExtra(EXTRA_SUBDIR) ?: "")
            val task = com.junkfood.seal.download.Task(url = sharedUrlCached, preferences = prefs)
            SessionTasks.add(task.id)
            get<com.junkfood.seal.download.DownloaderV2>().enqueue(task)
            android.widget.Toast.makeText(
                    this,
                    if (audio) "음원 받기 목록에 넣었어요" else "영상 받기 목록에 넣었어요",
                    android.widget.Toast.LENGTH_SHORT,
                )
                .show()
            finish()
            overridePendingTransition(0, 0)
            return
        }

        enableEdgeToEdge()

        window.run {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                setType(WindowManager.LayoutParams.TYPE_SYSTEM_ALERT)
            }
        }

        if (Build.VERSION.SDK_INT < 33) {
            runBlocking { setLanguage(PreferenceUtil.getLocaleFromPreference()) }
        }

        // 유튜브 앱 등에서 공유로 들어온 경우: 영상 / 음원 / 자막·가사 중 고르는 창을 먼저 띄운다
        if (intent.getStringExtra(EXTRA_MODE) == null) {
            val url = sharedUrlCached
            fun relaunch(m: String) {
                startActivity(
                    Intent(this, QuickDownloadActivity::class.java).apply {
                        action = Intent.ACTION_SEND
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                        putExtra(EXTRA_MODE, m)
                    }
                )
                finish()
            }
            setContent {
                SettingsProvider(calculateWindowSizeClass(this).widthSizeClass) {
                    SealTheme(darkTheme = LocalDarkTheme.current.isDarkTheme()) {
                        ShareChoiceDialog(
                            url = url,
                            onVideo = { relaunch(MODE_VIDEO) },
                            onAudio = { relaunch(MODE_AUDIO) },
                            onSubs = {
                                fetchSubtitlesOnly(url, App.applicationScope)
                                finish()
                            },
                            onDismiss = { finish() },
                        )
                    }
                }
            }
            return
        }

        val viewModel: DownloadDialogViewModel = getViewModel()

        // 검색 화면에서 '영상 받기'/'음원만 받기'를 눌러 온 경우: 받기 전 설정 창 없이 바로 받는다
        val mode = intent.getStringExtra(EXTRA_MODE)
        if (mode != null) {
            val audio = mode == MODE_AUDIO
            val prefs =
                DownloadUtil.DownloadPreferences.createFromPreferences()
                    .copy(extractAudio = audio, subFolder = intent.getStringExtra(EXTRA_SUBDIR) ?: "")
            if (com.tencent.mmkv.MMKV.defaultMMKV().decodeBool(ASK_FORMAT_KEY, false)) {
                // '받기 전에 형식 직접 고르기'를 켠 경우에만 화질 목록을 띄운다
                viewModel.postAction(Action.ShowSheet(listOf(sharedUrlCached)))
                viewModel.postAction(Action.FetchFormats(sharedUrlCached, audio, prefs))
            } else {
                SessionTasks.add(com.junkfood.seal.download.Task(url = sharedUrlCached, preferences = prefs).id)
                viewModel.postAction(Action.DownloadWithPreset(listOf(sharedUrlCached), prefs))
                android.widget.Toast.makeText(
                    this,
                    if (audio) "음원 받기를 시작했어요. 앱 첫 화면에서 진행 상황을 볼 수 있어요"
                    else "영상 받기를 시작했어요. 앱 첫 화면에서 진행 상황을 볼 수 있어요",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                finish()
                return
            }
        }

        setContent {
            SettingsProvider(calculateWindowSizeClass(this).widthSizeClass) {
                SealTheme(
                    darkTheme = LocalDarkTheme.current.isDarkTheme(),
                    isHighContrastModeEnabled = LocalDarkTheme.current.isHighContrastModeEnabled,
                ) {
                    var preferences by remember {
                        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
                    }

                    val sheetValue = viewModel.sheetValueFlow.collectAsStateWithLifecycle().value

                    val state = viewModel.sheetStateFlow.collectAsStateWithLifecycle().value

                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

                    val selectionState =
                        viewModel.selectionStateFlow.collectAsStateWithLifecycle().value

                    var showDialog by remember { mutableStateOf(false) }

                    LaunchedEffect(sheetValue, selectionState) {
                        if (sheetValue == DownloadDialogViewModel.SheetValue.Expanded) {
                            showDialog = true
                        } else if (sheetValue == DownloadDialogViewModel.SheetValue.Hidden) {
                            launch { sheetState.hide() }
                                .invokeOnCompletion {
                                    showDialog = false
                                    if (selectionState == SelectionState.Idle) {
                                        this@QuickDownloadActivity.finish()
                                    }
                                }
                        }
                    }

                    if (showDialog) {
                        DownloadDialog(
                            state = state,
                            sheetState = sheetState,
                            config = Config(),
                            preferences = preferences,
                            onPreferencesUpdate = { preferences = it },
                            onActionPost = { viewModel.postAction(it) },
                        )
                    }

                    when (selectionState) {
                        is SelectionState.FormatSelection ->
                            FormatPage(
                                state = selectionState,
                                onDismissRequest = {
                                    viewModel.postAction(Action.Reset)
                                    this.finish()
                                },
                            )

                        SelectionState.Idle -> {}
                        is SelectionState.PlaylistSelection -> {
                            PlaylistSelectionPage(
                                state = selectionState,
                                onDismissRequest = {
                                    viewModel.postAction(Action.Reset)
                                    this.finish()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
