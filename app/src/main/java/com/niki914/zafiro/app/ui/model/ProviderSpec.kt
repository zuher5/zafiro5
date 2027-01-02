package com.niki914.zafiro.app.ui.model

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.niki914.zafiro.app.R
import com.niki914.zafiro.repo.LlmProviderPreset
import com.niki914.zafiro.repo.LlmProviderPresets

sealed interface ProviderSpec {
    val preset: LlmProviderPreset
    val id: String get() = preset.id
    val brandName: String get() = preset.brandName
    val officialEndpoint: String get() = preset.officialEndpoint
    val exampleModelId: String get() = preset.exampleModelId
    val initialModelId: String? get() = preset.initialModelId
    val allowsCustomEndpointInNewConfig: Boolean get() = preset.allowsCustomEndpointInNewConfig
    val defaultProtocol: String get() = preset.defaultProtocol

    /** true 时 API Key 可为空，用于 KiloCode free / bansos proxy 等无 key 网关。 */
    val allowsEmptyApiKey: Boolean get() = false

    @get:StringRes
    val summaryRes: Int? get() = null

    @get:DrawableRes
    val iconRes: Int
    val tintIcon: Boolean
    val visualTokens: ProviderVisualTokens
}

data class ProviderVisualTokens(
    val button: ProviderButtonTokens,
)

data class ProviderButtonTokens(
    @ColorRes val darkContainerColorRes: Int? = null,
    @ColorRes val lightContainerColorRes: Int? = null,
    @ColorRes val darkContentColorRes: Int? = null,
    @ColorRes val lightContentColorRes: Int? = null,
    @ColorRes val darkIconColorRes: Int? = null,
    @ColorRes val lightIconColorRes: Int? = null,
)

object ProviderSpecs {
    val default: ProviderSpec = KiloFreeSpec

    val all: List<ProviderSpec> = listOf(
        KiloFreeSpec,
        OpenCodePIProxySpec,
        AnthropicSpec,
        OpenAiSpec,
        OpenRouterSpec,
        DeepSeekSpec,
        GoogleSpec,
        KimiSpec,
        BailianSpec,
        SiliconFlowSpec,
        VolcengineCodingPlanSpec,
        OpenCodeSpec,
        CommandCodeSpec,
    )

    fun find(providerId: String?): ProviderSpec {
        return all.firstOrNull { it.id == providerId } ?: default
    }
}

/**
 * 模型目录拉取的唯一门槛：endpoint 必填，API Key 仅在非无 key 网关时必填。
 * 配置页有两处入口（防抖拉取与手动刷新），都走这里，避免再出现「一处放行一处拦截」。
 */
internal fun canFetchModelCatalog(endpoint: String, apiKey: String, spec: ProviderSpec): Boolean {
    return endpoint.isNotBlank() && (apiKey.isNotBlank() || spec.allowsEmptyApiKey)
}

private data object VolcengineCodingPlanSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.volcengine
    override val iconRes: Int = R.drawable.volcengine
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_volcengine_button_dark_container,
            lightContainerColorRes = R.color.provider_volcengine_button_light_container,
            darkContentColorRes = R.color.provider_volcengine_button_dark_content,
            lightContentColorRes = R.color.provider_volcengine_button_light_content,
        ),
    )
}

private data object DeepSeekSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.deepseek
    override val iconRes: Int = R.drawable.deepseek
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_deepseek_button_dark_container,
            lightContainerColorRes = R.color.provider_deepseek_button_light_container,
            darkContentColorRes = R.color.provider_deepseek_button_dark_content,
            lightContentColorRes = R.color.provider_deepseek_button_light_content,
        ),
    )
}

private data object OpenAiSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.openai
    override val summaryRes: Int = R.string.ui_provider_official_and_relay_summary
    override val iconRes: Int = R.drawable.openai
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_openai_button_dark_container,
            lightContainerColorRes = R.color.provider_openai_button_light_container,
            darkContentColorRes = R.color.provider_openai_button_dark_content,
            lightContentColorRes = R.color.provider_openai_button_light_content,
        ),
    )
}

private data object AnthropicSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.anthropic
    override val summaryRes: Int = R.string.ui_provider_official_and_relay_summary
    override val iconRes: Int = R.drawable.anthropic
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_anthropic_button_dark_container,
            lightContainerColorRes = R.color.provider_anthropic_button_light_container,
            darkContentColorRes = R.color.provider_anthropic_button_dark_content,
            lightContentColorRes = R.color.provider_anthropic_button_light_content,
        ),
    )
}

private data object GoogleSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.google
    override val iconRes: Int = R.drawable.gemini
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object BailianSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.bailian
    override val iconRes: Int = R.drawable.bailian
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object KimiSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.kimi
    override val iconRes: Int = R.drawable.kimi
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object SiliconFlowSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.siliconflow
    override val iconRes: Int = R.drawable.siliconflow
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_siliconflow_button_dark_container,
            lightContainerColorRes = R.color.provider_siliconflow_button_light_container,
            darkContentColorRes = R.color.provider_siliconflow_button_dark_content,
            lightContentColorRes = R.color.provider_siliconflow_button_light_content,
        ),
    )
}

private data object OpenRouterSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.openrouter
    override val iconRes: Int = R.drawable.openrouter
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_openrouter_button_dark_container,
            lightContainerColorRes = R.color.provider_openrouter_button_light_container,
            darkContentColorRes = R.color.provider_openrouter_button_dark_content,
            lightContentColorRes = R.color.provider_openrouter_button_light_content,
            darkIconColorRes = R.color.provider_openrouter_icon_dark,
            lightIconColorRes = R.color.provider_openrouter_icon_light,
        ),
    )
}

private data object CommandCodeSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.commandCode
    override val iconRes: Int = R.drawable.command_code
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_command_code_button_dark_container,
            lightContainerColorRes = R.color.provider_command_code_button_light_container,
            darkContentColorRes = R.color.provider_command_code_button_dark_content,
            lightContentColorRes = R.color.provider_command_code_button_light_content,
        ),
    )
}

private data object OpenCodeSpec : ProviderSpec {
    override val preset: LlmProviderPreset = LlmProviderPresets.opencode
    override val iconRes: Int = R.drawable.opencode
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_opencode_button_dark_container,
            lightContainerColorRes = R.color.provider_opencode_button_light_container,
            darkContentColorRes = R.color.provider_opencode_button_dark_content,
            lightContentColorRes = R.color.provider_opencode_button_light_content,
        ),
    )
}

private data object KiloFreeSpec : ProviderSpec {
    override val id: String = "kilo-free"
    override val brandName: String = "KiloCode Free"
    override val officialEndpoint: String = "https://api.kilo.ai/api/gateway/chat/completions"
    override val exampleModelId: String = "kilo-auto/free"
    override val summaryRes: Int = R.string.ui_provider_kilo_free_summary
    override val allowsCustomEndpointInNewConfig: Boolean = true
    override val defaultProtocol: String = "openai-chat-completions"
    override val allowsEmptyApiKey: Boolean = true
    override val iconRes: Int = R.drawable.kilo
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object OpenCodePIProxySpec : ProviderSpec {
    override val id: String = "opencode-pi"
    override val brandName: String = "OpenCode PI"
    override val officialEndpoint: String = "http://127.0.0.1:18080/v1/chat/completions"
    override val exampleModelId: String = "deepseek-v4.1-flash-free"
    override val summaryRes: Int = R.string.ui_provider_opencode_pi_summary
    override val allowsCustomEndpointInNewConfig: Boolean = true
    override val defaultProtocol: String = "openai-chat-completions"
    override val allowsEmptyApiKey: Boolean = true
    override val iconRes: Int = R.drawable.opencode_pi
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}
