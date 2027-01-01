package dev.saltupdater.ui.compose

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.GitHubClient
import dev.saltupdater.ui.SettingsController
import dev.saltupdater.ui.Theme
import java.awt.Window
import javax.swing.SwingUtilities

/**
 * Interactive 5-step Chinese guide for creating, configuring, and verifying
 * a GitHub Personal Access Token (Fine-grained PAT recommended, Classic PAT compatible).
 *
 * Security guarantees:
 * - Token input masked by default with explicit Show/Hide toggle.
 * - Live verification runs off-EDT via GET /user without mutating saved config.
 * - Existing valid token is NEVER overwritten if verification fails.
 * - Raw token is never logged or echoed in error banners.
 */
object ComposeTokenGuideWindow {
    private const val WINDOW_KEY = "github-token-guide"

    const val FINE_GRAINED_CREATE_URL =
        "https://github.com/settings/personal-access-tokens/new?name=Salt+Player+Mod+Updater&description=Salt+Player+Plugin+Center+read-only+access"
    const val CLASSIC_CREATE_URL =
        "https://github.com/settings/tokens/new?description=Salt+Player+Mod+Updater"

    @JvmStatic
    fun open(owner: Window?, theme: Theme, controller: SettingsController): Window? {
        var opened: Window? = null
        val act = Runnable {
            val handle = ComposeWindowFactory.createOrFocus(
                key = WINDOW_KEY,
                title = "如何获取 GitHub Token",
                owner = owner,
                theme = theme,
                width = 700,
                height = 680,
                minWidth = 600,
                minHeight = 540
            ) { h ->
                val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                SaltComposeTheme(state = themeState) {
                    TokenGuideScreen(handle = h, controller = controller)
                }
            }
            handle.focusWindow()
            opened = handle.window
        }
        if (SwingUtilities.isEventDispatchThread()) act.run() else SwingUtilities.invokeLater(act)
        return opened
    }
}

@Composable
private fun TokenGuideScreen(
    handle: ComposeWindowHandle,
    controller: SettingsController
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val scrollState = rememberScrollState()

    var settingsState by remember(controller) { mutableStateOf(controller.state()) }
    DisposableEffect(controller) {
        val sub = controller.subscribe { s -> settingsState = s }
        onDispose { sub.cancel() }
    }

    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var verifying by remember { mutableStateOf(false) }
    var verifyResult by remember { mutableStateOf<GitHubClient.TokenVerificationResult?>(null) }
    var saveSucceeded by remember { mutableStateOf(false) }

    val hasExistingToken = settingsState.saved.githubToken.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape) {
                    handle.close()
                    true
                } else false
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · 如何获取 GitHub Token",
            onClose = { handle.close() }
        )

        // Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BasicText(
                text = "如何获取并配置 GitHub Token",
                style = typo.h2.copy(color = colors.text, fontWeight = FontWeight.Bold)
            )
            BasicText(
                text = "匿名访问 GitHub API 每小时仅限 60 次请求；配置个人只读 Token 后可提升至 5,000 次/小时，搜索与更新更稳定。",
                style = typo.meta.copy(color = colors.muted)
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(end = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // === Step 1 ===
                GuideStepCard(step = 1, title = "进入 GitHub Token 创建页面") {
                    BasicText(
                        text = "GitHub Token 是插件访问 GitHub 服务时使用的个人访问凭据。推荐优先使用权限更细、更安全的 Fine-grained Token；如遇到旧组织策略限制，也可使用 Classic Token（兼容模式）。",
                        style = typo.small.copy(color = colors.textBody)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SaltButton(
                            text = "创建 Fine-grained Token（推荐）",
                            primary = true,
                            onClick = { DesktopUtil.open(ComposeTokenGuideWindow.FINE_GRAINED_CREATE_URL) }
                        )
                        SaltButton(
                            text = "创建 Classic Token（兼容模式）",
                            onClick = { DesktopUtil.open(ComposeTokenGuideWindow.CLASSIC_CREATE_URL) }
                        )
                    }
                }

                // === Step 2 ===
                GuideStepCard(step = 2, title = "填写 Token 基本信息") {
                    BasicText(
                        text = "Fine-grained Token 创建链接已自动预填安全名称与描述，你只需核对以下字段：",
                        style = typo.small.copy(color = colors.textBody)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surface)
                            .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FieldGuideRow("Token name", "Salt Player 插件中心（可自定义）")
                        FieldGuideRow("Description", "用于插件中心只读访问 GitHub 服务")
                        FieldGuideRow("Expiration", "建议选择 90 天或 1 年等合理有效期，到期后可随时重建")
                        FieldGuideRow("Resource owner", "保持为你自己的 GitHub 账号即可")
                        FieldGuideRow("Repository access", "普通用户保持默认 Public repositories（仅公开仓库）即可")
                    }
                }

                // === Step 3 ===
                GuideStepCard(step = 3, title = "选择权限（最小授权原则）") {
                    BasicText(
                        text = "本插件仅调用公开仓库搜索、Release 检查、README 读取与安装包下载等只读接口，不需要任何写入（Write）权限。",
                        style = typo.small.copy(color = colors.textBody)
                    )

                    // Public repositories (recommended)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.success.copy(alpha = if (colors.dark) 0.12f else 0.08f))
                            .border(1.dp, colors.success.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        BasicText(
                            text = "场景 A：访问公开插件仓库（绝大多数用户 · 推荐）",
                            style = typo.small.copy(color = colors.success, fontWeight = FontWeight.SemiBold)
                        )
                        BasicText(
                            text = "• Fine-grained Token：Repository access 选择 Public repositories（只读），无需勾选任何额外权限，即可满足市场搜索、检查更新、README 预览与下载全部功能。",
                            style = typo.meta.copy(color = colors.textBody)
                        )
                        BasicText(
                            text = "• Classic Token（兼容模式）：可以不勾选任何 scope 直接生成，同样可获得 5,000 次/小时的公开仓库只读配额。",
                            style = typo.meta.copy(color = colors.textBody)
                        )
                    }

                    // Private repositories (optional)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surface)
                            .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        BasicText(
                            text = "场景 B：访问个人私有插件仓库（仅可选，非必需）",
                            style = typo.small.copy(color = colors.text, fontWeight = FontWeight.SemiBold)
                        )
                        BasicText(
                            text = "• Fine-grained Token：选择 Only select repositories 勾选目标私有仓库，在 Repository permissions 中仅开启 Contents → Read-only（用于读取私有 Release、README 与安装包；Metadata → Read-only 会由 GitHub 自动勾选）。未授予时无法检查私有仓库更新，但不影响所有公开插件。",
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                        BasicText(
                            text = "• Classic Token：仅在确实需要访问私有仓库时勾选 repo。",
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                    }
                }

                // === Step 4 ===
                GuideStepCard(step = 4, title = "生成并复制 Token") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BasicText("1. 滚动到 GitHub 页面底部，点击绿色按钮 Generate token。", style = typo.small.copy(color = colors.textBody))
                        BasicText("2. 生成成功后，立即点击右侧复制图标保存完整 Token。", style = typo.small.copy(color = colors.textBody))
                        BasicText("3. GitHub 只在生成瞬间展示一次完整 Token，关闭或刷新页面后无法再次查看，遗失需重新创建。", style = typo.small.copy(color = colors.textBody))
                    }
                    // Highlighted security callout
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.danger.copy(alpha = if (colors.dark) 0.14f else 0.08f))
                            .border(1.dp, colors.danger.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        BasicText(
                            text = "安全提示：Token 相当于个人访问凭据，请勿发送给他人、截图分享或粘贴到公开仓库。",
                            style = typo.small.copy(color = colors.danger, fontWeight = FontWeight.SemiBold)
                        )
                    }
                }

                // === Step 5 ===
                GuideStepCard(step = 5, title = "粘贴并验证 Token") {
                    if (hasExistingToken && verifyResult == null) {
                        BasicText(
                            text = "当前已配置 GitHub Token（验证新 Token 失败时，不会覆盖原有有效 Token）。",
                            style = typo.meta.copy(color = colors.muted)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surface)
                                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            BasicTextField(
                                value = tokenInput,
                                onValueChange = { next ->
                                    tokenInput = next
                                    if (verifyResult != null) {
                                        verifyResult = null
                                        saveSucceeded = false
                                    }
                                },
                                singleLine = true,
                                textStyle = typo.small.copy(color = colors.text),
                                cursorBrush = SolidColor(colors.accentBlue),
                                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                                decorationBox = { inner ->
                                    if (tokenInput.isEmpty()) {
                                        BasicText(
                                            text = "粘贴生成的 github_pat_... 或 ghp_... Token",
                                            style = typo.small.copy(color = colors.textFaint)
                                        )
                                    }
                                    inner()
                                }
                            )
                        }
                        SaltButton(
                            text = if (showToken) "隐藏" else "显示",
                            onClick = { showToken = !showToken }
                        )
                        SaltButton(
                            text = if (verifying) "验证中…" else "保存并验证",
                            primary = true,
                            enabled = !verifying,
                            onClick = {
                                val candidate = tokenInput.trim()
                                verifying = true
                                verifyResult = null
                                saveSucceeded = false
                                controller.verifyGitHubToken(candidate).whenComplete { res, err ->
                                    val finalRes = res ?: GitHubClient.classifyVerificationError(
                                        0, "", null, GitHubClient.detectTokenType(candidate), err, candidate
                                    )
                                    val savedOk = if (finalRes.valid()) {
                                        controller.saveVerifiedGitHubTokenImmediate(candidate, finalRes)
                                    } else {
                                        false
                                    }
                                    SwingUtilities.invokeLater {
                                        if (!handle.isDisposed()) {
                                            verifying = false
                                            verifyResult = finalRes
                                            saveSucceeded = savedOk
                                        }
                                    }
                                }
                            }
                        )
                    }

                    val res = verifyResult
                    if (res != null) {
                        val accent = if (res.valid()) colors.success else colors.danger
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = if (colors.dark) 0.14f else 0.08f))
                                .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            BasicText(
                                text = if (res.valid()) {
                                    buildString {
                                        append(res.message())
                                        if (res.username().isNotBlank()) append(" · @").append(res.username())
                                        if (res.tokenType().isNotBlank()) append("（").append(res.tokenType()).append("）")
                                    }
                                } else {
                                    "验证失败：${res.message()}"
                                },
                                style = typo.small.copy(color = accent, fontWeight = FontWeight.SemiBold)
                            )
                            val detailLine = if (res.valid()) {
                                (if (saveSucceeded) "已安全保存至本机配置。" else "已认证，但写入配置失败。") +
                                    (if (res.hint().isNotBlank()) " ${res.hint()}" else "")
                            } else {
                                (if (res.hint().isNotBlank()) res.hint() + " " else "") +
                                    (if (hasExistingToken) "原有已保存的 Token 未被覆盖。" else "")
                            }
                            if (detailLine.isNotBlank()) {
                                BasicText(
                                    text = detailLine.trim(),
                                    style = typo.meta.copy(color = colors.textBody)
                                )
                            }
                        }
                    }
                }
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            )
        }

        // Bottom footer bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BasicText(
                text = if (hasExistingToken) "状态：已配置 GitHub Token" else "状态：当前为匿名模式（60 次/小时）",
                style = typo.meta.copy(color = if (hasExistingToken) colors.success else colors.textFaint)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SaltButton("返回 Token 配置", onClick = {
                    controller.triggerReturnToSettings()
                    handle.close()
                })
                SaltButton("关闭", onClick = { handle.close() })
            }
        }
    }
}

@Composable
private fun GuideStepCard(
    step: Int,
    title: String,
    content: @Composable () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceAlt)
            .border(1.dp, colors.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(colors.accentBlue),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    text = step.toString(),
                    style = typo.meta.copy(color = Color.White, fontWeight = FontWeight.Bold)
                )
            }
            BasicText(
                text = "第 $step 步：$title",
                style = typo.bodyBold.copy(color = colors.text)
            )
        }
        content()
    }
}

@Composable
private fun FieldGuideRow(fieldName: String, suggestion: String) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        BasicText(
            text = fieldName,
            style = typo.meta.copy(color = colors.accentBlue, fontWeight = FontWeight.SemiBold),
            modifier = Modifier.width(128.dp)
        )
        BasicText(
            text = suggestion,
            style = typo.meta.copy(color = colors.textBody),
            modifier = Modifier.weight(1f)
        )
    }
}
