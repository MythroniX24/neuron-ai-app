package com.neuron.ai.data.provider

/**
 * Comprehensive prebuilt provider catalog. Picking a preset fills the add-provider
 * workflow cleanly (OAuth PKCE for Google Antigravity, zero-key free gateways,
 * major labs, fast inference clouds, and local OpenAI-compatible servers).
 */
data class ProviderPreset(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val apiKeyUrl: String,
    val notes: String,
    val defaultModels: List<String> = emptyList(),
    val requiresApiKey: Boolean = true,
    val category: Category = Category.LABS,
    val accentHex: Long = 0xFF6366F1,
    val badge: String? = null
) {
    enum class Category(val label: String) {
        OAUTH_FREE("OAuth & Free"),
        LABS("Major Labs"),
        FAST_CLOUD("Gateways & Cloud"),
        LOCAL_CUSTOM("Local & Custom")
    }
}

private class PresetSearchEntry(
    val preset: ProviderPreset,
    val searchBlobLower: String,
    val badgeLower: String,
    val normalizedBaseUrl: String
)

object ProviderPresets {

    val ALL = listOf(
        // ---- OAuth & Zero-Key Free ------------------------------------------
        ProviderPreset(
            id = "antigravity",
            displayName = "Google Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            apiKeyUrl = "accounts.google.com",
            notes = "Sign in with Google via OAuth to import Gemini & Claude models directly.",
            requiresApiKey = false,
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFF3B82F6,
            badge = "OAuth"
        ),
        ProviderPreset(
            id = "omniroute",
            displayName = "OmniRoute",
            baseUrl = "http://127.0.0.1:20128/v1",
            apiKeyUrl = "http://127.0.0.1:20128/dashboard",
            notes = "Universal local AI gateway & auto-fallback router (one-tap install, auto-start & model import).",
            defaultModels = listOf("auto", "auto/coding", "auto/fast"),
            requiresApiKey = false,
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFF06B6D4,
            badge = "Router"
        ),
        ProviderPreset(
            id = "kilo",
            displayName = "Kilo AI",
            baseUrl = "https://ai-gateway.kilo.ai/api/v1",
            apiKeyUrl = "kilo.ai",
            notes = "Zero-key free gateway models (kilo-auto/free).",
            defaultModels = listOf("kilo-auto/free"),
            requiresApiKey = false,
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFF10B981,
            badge = "Free"
        ),
        ProviderPreset(
            id = "pollinations",
            displayName = "Pollinations AI",
            baseUrl = "https://text.pollinations.ai/openai",
            apiKeyUrl = "pollinations.ai",
            notes = "Free streaming OpenAI, Mistral, Qwen & DeepSeek without keys.",
            defaultModels = listOf("openai", "mistral", "qwen-coder", "deepseek-r1"),
            requiresApiKey = false,
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFFEC4899,
            badge = "Free"
        ),
        ProviderPreset(
            id = "opencode",
            displayName = "OpenCode Zen / Console",
            baseUrl = "https://opencode.ai/zen/v1",
            apiKeyUrl = "opencode.ai/zen",
            notes = "OpenCode Zen gateway — free unkeyed access is restricted by OpenCode to its official app. Enter your OpenCode Console / OpenCode Go API key to use models here.",
            defaultModels = listOf(
                "big-pickle",
                "mimo-v2.6-flash-free",
                "deepseek-v4.1-flash-free",
                "nemotron-3.5-super-vl-free",
                "flint-v1.1-free",
                "hy4-flash-free"
            ),
            requiresApiKey = true,
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF8B5CF6,
            badge = "Keyed"
        ),

        // ---- Major AI Labs --------------------------------------------------
        ProviderPreset(
            id = "openai",
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            apiKeyUrl = "platform.openai.com/api-keys",
            notes = "GPT-4o, GPT-4.1, o3, o4-mini with vision & native tools.",
            defaultModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1", "o4-mini"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF10A37F
        ),
        ProviderPreset(
            id = "anthropic",
            displayName = "Anthropic Claude",
            baseUrl = "https://api.anthropic.com/v1",
            apiKeyUrl = "console.anthropic.com/settings/keys",
            notes = "Claude Sonnet, Opus & Haiku via Anthropic's OpenAI-compatible API.",
            defaultModels = listOf("claude-sonnet-4-5-20250929", "claude-opus-4-1-20250805", "claude-3-5-haiku-latest"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFD97706
        ),
        ProviderPreset(
            id = "gemini",
            displayName = "Google Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            apiKeyUrl = "aistudio.google.com/apikey",
            notes = "Gemini 2.5 Pro & Flash via Google AI Studio API key.",
            defaultModels = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF4285F4
        ),
        ProviderPreset(
            id = "deepseek",
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            apiKeyUrl = "platform.deepseek.com/api_keys",
            notes = "DeepSeek-V3 chat & DeepSeek-R1 reasoning models.",
            defaultModels = listOf("deepseek-chat", "deepseek-reasoner"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF4F46E5
        ),
        ProviderPreset(
            id = "xai",
            displayName = "xAI (Grok)",
            baseUrl = "https://api.x.ai/v1",
            apiKeyUrl = "console.x.ai",
            notes = "Grok flagship & coding models with tools & vision.",
            defaultModels = listOf("grok-3", "grok-3-mini"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF1E293B
        ),
        ProviderPreset(
            id = "mistral",
            displayName = "Mistral AI",
            baseUrl = "https://api.mistral.ai/v1",
            apiKeyUrl = "console.mistral.ai/api-keys",
            notes = "Mistral Large, Codestral & Pixtral multimodal models.",
            defaultModels = listOf("mistral-large-latest", "codestral-latest", "pixtral-large-latest"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFF97316
        ),
        ProviderPreset(
            id = "cohere",
            displayName = "Cohere",
            baseUrl = "https://api.cohere.ai/compatibility/v1",
            apiKeyUrl = "dashboard.cohere.com/api-keys",
            notes = "Command A & Command R+ enterprise reasoning models.",
            defaultModels = listOf("command-a-03-2025", "command-r-plus"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF39594D
        ),
        ProviderPreset(
            id = "qwen",
            displayName = "Alibaba Qwen",
            baseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
            apiKeyUrl = "dashscope.console.aliyun.com",
            notes = "Qwen3, Qwen-Max & Qwen-Coder via DashScope international.",
            defaultModels = listOf("qwen-max", "qwen-plus", "qwen-coder-plus"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "moonshot",
            displayName = "Moonshot (Kimi)",
            baseUrl = "https://api.moonshot.ai/v1",
            apiKeyUrl = "platform.moonshot.ai",
            notes = "Kimi K2 & long-context Moonshot models.",
            defaultModels = listOf("kimi-k2-0711-preview", "moonshot-v1-128k"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "zhipu",
            displayName = "Zhipu GLM",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            apiKeyUrl = "open.bigmodel.cn",
            notes = "GLM-4.5 & GLM-4-Plus bilingual coding & vision models.",
            defaultModels = listOf("glm-4-plus", "glm-4-flash"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF2563EB
        ),

        // ---- Fast Gateways & Inference Clouds -------------------------------
        ProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            apiKeyUrl = "openrouter.ai/keys",
            notes = "Unified gateway to 300+ models from every lab + free tier.",
            defaultModels = listOf("openrouter/auto"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6366F1,
            badge = "300+ Models"
        ),
        ProviderPreset(
            id = "groq",
            displayName = "Groq",
            baseUrl = "https://api.groq.com/openai/v1",
            apiKeyUrl = "console.groq.com/keys",
            notes = "Ultra-low-latency LPU inference for Llama, Qwen & DeepSeek.",
            defaultModels = listOf("llama-3.3-70b-versatile", "qwen/qwen3-32b"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFF55036,
            badge = "Ultra Fast"
        ),
        ProviderPreset(
            id = "together",
            displayName = "Together AI",
            baseUrl = "https://api.together.xyz/v1",
            apiKeyUrl = "api.together.ai/settings/api-keys",
            notes = "High-speed serverless open-weights Llama, Qwen & DeepSeek.",
            defaultModels = listOf("meta-llama/Llama-3.3-70B-Instruct-Turbo", "deepseek-ai/DeepSeek-V3"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0F62FE
        ),
        ProviderPreset(
            id = "fireworks",
            displayName = "Fireworks AI",
            baseUrl = "https://api.fireworks.ai/inference/v1",
            apiKeyUrl = "fireworks.ai/account/api-keys",
            notes = "Fast production serverless inference with JSON & tool calling.",
            defaultModels = listOf("accounts/fireworks/models/deepseek-v3"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFE11D48
        ),
        ProviderPreset(
            id = "cerebras",
            displayName = "Cerebras",
            baseUrl = "https://api.cerebras.ai/v1",
            apiKeyUrl = "cloud.cerebras.ai",
            notes = "Wafer-scale instant token generation for Llama & Qwen.",
            defaultModels = listOf("llama-3.3-70b", "qwen-3-32b"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7E22CE,
            badge = "Instant"
        ),
        ProviderPreset(
            id = "sambanova",
            displayName = "SambaNova Cloud",
            baseUrl = "https://api.sambanova.ai/v1",
            apiKeyUrl = "cloud.sambanova.ai/apis",
            notes = "High-throughput RDU inference for Llama 3.3 & DeepSeek.",
            defaultModels = listOf("Meta-Llama-3.3-70B-Instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEA580C
        ),
        ProviderPreset(
            id = "perplexity",
            displayName = "Perplexity",
            baseUrl = "https://api.perplexity.ai",
            apiKeyUrl = "perplexity.ai/settings/api",
            notes = "Sonar web-grounded search & deep-research models.",
            defaultModels = listOf("sonar-pro", "sonar", "sonar-reasoning-pro"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF06B6D4
        ),
        ProviderPreset(
            id = "nvidia",
            displayName = "NVIDIA NIM",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            apiKeyUrl = "build.nvidia.com",
            notes = "Free developer credits & enterprise NVIDIA-hosted models.",
            defaultModels = listOf("meta/llama-3.3-70b-instruct", "deepseek-ai/deepseek-r1"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF76B900
        ),
        ProviderPreset(
            id = "huggingface",
            displayName = "Hugging Face",
            baseUrl = "https://router.huggingface.co/v1",
            apiKeyUrl = "huggingface.co/settings/tokens",
            notes = "Unified Hugging Face Inference Providers router.",
            defaultModels = listOf("Qwen/Qwen2.5-Coder-32B-Instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFFACC15
        ),
        ProviderPreset(
            id = "github_models",
            displayName = "GitHub Models",
            baseUrl = "https://models.inference.ai.azure.com",
            apiKeyUrl = "github.com/settings/tokens",
            notes = "Use your GitHub PAT to run GPT-4o, DeepSeek & Llama.",
            defaultModels = listOf("gpt-4o", "gpt-4o-mini"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6E5494
        ),
        ProviderPreset(
            id = "hyperbolic",
            displayName = "Hyperbolic",
            baseUrl = "https://api.hyperbolic.xyz/v1",
            apiKeyUrl = "app.hyperbolic.xyz",
            notes = "Open-weights GPU cloud inference for DeepSeek & Qwen.",
            defaultModels = listOf("deepseek-ai/DeepSeek-V3"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF14B8A6
        ),
        ProviderPreset(
            id = "novita",
            displayName = "Novita AI",
            baseUrl = "https://api.novita.ai/v3/openai",
            apiKeyUrl = "novita.ai/settings/key-management",
            notes = "Affordable serverless LLMs with OpenAI compatibility.",
            defaultModels = listOf("deepseek/deepseek-v3-turbo"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF9333EA
        ),
        ProviderPreset(
            id = "deepinfra",
            displayName = "DeepInfra",
            baseUrl = "https://api.deepinfra.com/v1/openai",
            apiKeyUrl = "deepinfra.com/dash/api_keys",
            notes = "Fast serverless DeepSeek, Llama & Qwen inference.",
            defaultModels = listOf("deepseek-ai/DeepSeek-V3", "meta-llama/Llama-3.3-70B-Instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "siliconflow",
            displayName = "SiliconFlow",
            baseUrl = "https://api.siliconflow.com/v1",
            apiKeyUrl = "cloud.siliconflow.com",
            notes = "High-speed DeepSeek, Qwen & GLM cloud endpoints.",
            defaultModels = listOf("deepseek-ai/DeepSeek-V3", "Qwen/Qwen2.5-72B-Instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "chutes",
            displayName = "Chutes AI",
            baseUrl = "https://llm.chutes.ai/v1",
            apiKeyUrl = "chutes.ai",
            notes = "Decentralized serverless inference with free & pro tiers.",
            defaultModels = listOf("deepseek-ai/DeepSeek-V3-0324"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "venice",
            displayName = "Venice AI",
            baseUrl = "https://api.venice.ai/api/v1",
            apiKeyUrl = "venice.ai/settings/api",
            notes = "Private uncensored open-weights inference API.",
            defaultModels = listOf("llama-3.3-70b", "deepseek-r1-671b"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEA580C
        ),
        ProviderPreset(
            id = "requesty",
            displayName = "Requesty",
            baseUrl = "https://router.requesty.ai/v1",
            apiKeyUrl = "app.requesty.ai",
            notes = "Unified multi-provider LLM router with caching & analytics.",
            defaultModels = listOf("openai/gpt-4o", "anthropic/claude-sonnet-4-5"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4F46E5,
            badge = "Gateway"
        ),
        ProviderPreset(
            id = "aimlapi",
            displayName = "AI/ML API",
            baseUrl = "https://api.aimlapi.com/v1",
            apiKeyUrl = "aimlapi.com/app/keys",
            notes = "200+ text, reasoning, code & vision models via one key.",
            defaultModels = listOf("gpt-4o", "deepseek-chat"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF06B6D4
        ),
        ProviderPreset(
            id = "featherless",
            displayName = "Featherless AI",
            baseUrl = "https://api.featherless.ai/v1",
            apiKeyUrl = "featherless.ai/account/api-keys",
            notes = "Flat-rate serverless access to thousands of Hugging Face LLMs.",
            defaultModels = listOf("meta-llama/Meta-Llama-3.1-70B-Instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "baseten",
            displayName = "Baseten",
            baseUrl = "https://inference.baseten.co/v1",
            apiKeyUrl = "app.baseten.co/settings/api_keys",
            notes = "Dedicated low-latency production model APIs.",
            defaultModels = listOf("deepseek-ai/DeepSeek-V3"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF14B8A6
        ),
        ProviderPreset(
            id = "kluster",
            displayName = "Kluster AI",
            baseUrl = "https://api.kluster.ai/v1",
            apiKeyUrl = "platform.kluster.ai",
            notes = "Adaptive & batch cloud inference for Llama and DeepSeek.",
            defaultModels = listOf("klusterai/Meta-Llama-3.3-70B-Instruct-Turbo"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF8B5CF6
        ),
        ProviderPreset(
            id = "scaleway",
            displayName = "Scaleway AI",
            baseUrl = "https://api.scaleway.ai/v1",
            apiKeyUrl = "console.scaleway.com",
            notes = "European sovereign Generative APIs (Llama, Mistral, Qwen).",
            defaultModels = listOf("llama-3.3-70b-instruct", "qwen2.5-coder-32b-instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4C1D95
        ),
        ProviderPreset(
            id = "yi",
            displayName = "01.AI (Yi)",
            baseUrl = "https://api.lingyiwanwu.com/v1",
            apiKeyUrl = "platform.01.ai",
            notes = "Yi Lightning & Yi Vision OpenAI-compatible endpoints.",
            defaultModels = listOf("yi-lightning"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0F766E
        ),
        ProviderPreset(
            id = "azure_ai",
            displayName = "Azure AI Foundry",
            baseUrl = "https://YOUR-RESOURCE.services.ai.azure.com/models",
            apiKeyUrl = "ai.azure.com",
            notes = "Microsoft Azure OpenAI & AI Foundry model inference.",
            defaultModels = listOf("gpt-4o", "DeepSeek-R1"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0078D4,
            badge = "Enterprise"
        ),
        ProviderPreset(
            id = "cloudflare",
            displayName = "Cloudflare Workers AI",
            baseUrl = "https://api.cloudflare.com/client/v4/accounts/YOUR-ACCOUNT/ai/v1",
            apiKeyUrl = "dash.cloudflare.com",
            notes = "Edge inference across Cloudflare global network.",
            defaultModels = listOf("@cf/meta/llama-3.3-70b-instruct-fp8-fast"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFF97316
        ),
        ProviderPreset(
            id = "replicate",
            displayName = "Replicate OpenAI Proxy",
            baseUrl = "https://openai-proxy.replicate.com/v1",
            apiKeyUrl = "replicate.com/account/api-tokens",
            notes = "Run open-weights models on Replicate via OpenAI schema.",
            defaultModels = listOf("meta/meta-llama-3-70b-instruct"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF1F2937
        ),

        // ---- Extended Labs, Regional Clouds, Inference Hosts & Local Servers ---
        ProviderPreset(
            id = "ai21",
            displayName = "AI21 Labs (Jamba)",
            baseUrl = "https://api.ai21.com/studio/v1",
            apiKeyUrl = "studio.ai21.com",
            notes = "Jamba hybrid Mamba-Transformer long-context enterprise models.",
            defaultModels = listOf("jamba-large-1.6", "jamba-mini-1.6"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF6366F1
        ),
        ProviderPreset(
            id = "minimax",
            displayName = "MiniMax",
            baseUrl = "https://api.minimaxi.chat/v1",
            apiKeyUrl = "platform.minimaxi.com",
            notes = "MiniMax-01 and ABAB multimodal & long-context models.",
            defaultModels = listOf("MiniMax-Text-01"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFEC4899
        ),
        ProviderPreset(
            id = "stepfun",
            displayName = "StepFun",
            baseUrl = "https://api.stepfun.com/v1",
            apiKeyUrl = "platform.stepfun.com",
            notes = "Step-2 and Step-1V reasoning & multimodal series.",
            defaultModels = listOf("step-2-16k", "step-1-flash"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF3B82F6
        ),
        ProviderPreset(
            id = "baichuan",
            displayName = "Baichuan AI",
            baseUrl = "https://api.baichuan-ai.com/v1",
            apiKeyUrl = "platform.baichuan-ai.com",
            notes = "Baichuan4 turbo & enterprise chat endpoints.",
            defaultModels = listOf("Baichuan4-Turbo"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFF97316
        ),
        ProviderPreset(
            id = "bytedance_ark",
            displayName = "ByteDance Ark (Doubao)",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            apiKeyUrl = "console.volcengine.com/ark",
            notes = "Doubao Pro, Seed & DeepSeek hosted on Volcengine Ark.",
            defaultModels = listOf("doubao-1-5-pro-32k"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "baidu_qianfan",
            displayName = "Baidu Qianfan (ERNIE)",
            baseUrl = "https://qianfan.baidubce.com/v2",
            apiKeyUrl = "console.bce.baidu.com/qianfan",
            notes = "ERNIE 4.5, X1 & DeepSeek OpenAI-compatible v2 API.",
            defaultModels = listOf("ernie-4.5-turbo-32k"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "tencent_hunyuan",
            displayName = "Tencent Hunyuan",
            baseUrl = "https://api.hunyuan.cloud.tencent.com/v1",
            apiKeyUrl = "cloud.tencent.com/product/hunyuan",
            notes = "Hunyuan TurboS & Vision OpenAI-compatible endpoints.",
            defaultModels = listOf("hunyuan-turbos-latest"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0284C7
        ),
        ProviderPreset(
            id = "sensetime",
            displayName = "SenseTime SenseNova",
            baseUrl = "https://api.sensenova.cn/compatible-mode/v1",
            apiKeyUrl = "platform.sensenova.cn",
            notes = "SenseChat 5 & SenseNova multimodal endpoints.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "spark_xfyun",
            displayName = "iFlytek Spark",
            baseUrl = "https://spark-api-open.xf-yun.com/v1",
            apiKeyUrl = "xinghuo.xfyun.cn",
            notes = "Spark Max & Lite OpenAI-compatible cloud API.",
            defaultModels = listOf("generalv3.5"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0D9488
        ),
        ProviderPreset(
            id = "meta_llama_api",
            displayName = "Meta Llama API",
            baseUrl = "https://api.llama.com/compat/v1",
            apiKeyUrl = "llama.developer.meta.com",
            notes = "Official Llama 4 Maverick & Scout developer endpoint.",
            defaultModels = listOf("Llama-4-Maverick-17B-128E-Instruct-FP8"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0668E1
        ),
        ProviderPreset(
            id = "writer_palmyra",
            displayName = "Writer (Palmyra)",
            baseUrl = "https://api.writer.com/v1",
            apiKeyUrl = "dev.writer.com",
            notes = "Palmyra X5, Med & Fin enterprise specialized LLMs.",
            defaultModels = listOf("palmyra-x-004"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF111827
        ),
        ProviderPreset(
            id = "reka",
            displayName = "Reka AI",
            baseUrl = "https://api.reka.ai/v1",
            apiKeyUrl = "platform.reka.ai",
            notes = "Reka Core & Flash multimodal text, image & video reasoning.",
            defaultModels = listOf("reka-flash", "reka-core"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF4F46E5
        ),
        ProviderPreset(
            id = "upstage",
            displayName = "Upstage Solar",
            baseUrl = "https://api.upstage.ai/v1/solar",
            apiKeyUrl = "console.upstage.ai",
            notes = "Solar Pro & Mini fast multilingual models.",
            defaultModels = listOf("solar-pro", "solar-mini"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF8B5CF6
        ),
        ProviderPreset(
            id = "sarvam",
            displayName = "Sarvam AI",
            baseUrl = "https://api.sarvam.ai/v1",
            apiKeyUrl = "dashboard.sarvam.ai",
            notes = "Sarvam-M & Indic voice/text intelligence API.",
            defaultModels = listOf("sarvam-m"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFF59E0B
        ),
        ProviderPreset(
            id = "krutrim",
            displayName = "Krutrim Cloud",
            baseUrl = "https://cloud.olakrutrim.com/v1",
            apiKeyUrl = "cloud.olakrutrim.com",
            notes = "Krutrim & hosted open-weight models in India cloud.",
            defaultModels = listOf("Krutrim-spectre-v2"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "aleph_alpha",
            displayName = "Aleph Alpha (Pharia)",
            baseUrl = "https://api.aleph-alpha.com",
            apiKeyUrl = "app.aleph-alpha.com",
            notes = "Sovereign European Luminous & Pharia AI models.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF334155
        ),
        ProviderPreset(
            id = "inception_mercury",
            displayName = "Inception (Mercury)",
            baseUrl = "https://api.inceptionlabs.ai/v1",
            apiKeyUrl = "platform.inceptionlabs.ai",
            notes = "Ultra-fast diffusion-based Mercury Coder LLM.",
            defaultModels = listOf("mercury-coder-small"),
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "arcee",
            displayName = "Arcee AI",
            baseUrl = "https://conductor.arcee.ai/v1",
            apiKeyUrl = "conductor.arcee.ai",
            notes = "Arcee Virtuoso & Caller model family.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF059669
        ),
        ProviderPreset(
            id = "morph",
            displayName = "Morph LLM",
            baseUrl = "https://api.morphllm.com/v1",
            apiKeyUrl = "morphllm.com",
            notes = "Ultra-fast code edit apply & fast-apply endpoint.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF6366F1
        ),
        ProviderPreset(
            id = "relace",
            displayName = "Relace AI",
            baseUrl = "https://instantapply.endpoint.relace.run/v1",
            apiKeyUrl = "app.relace.ai",
            notes = "Instant code diff & repository apply models.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF3B82F6
        ),
        ProviderPreset(
            id = "coze",
            displayName = "Coze OpenAI Bridge",
            baseUrl = "https://api.coze.com/open_api/v2",
            apiKeyUrl = "coze.com",
            notes = "ByteDance Coze bot & workflow API.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4F46E5
        ),
        ProviderPreset(
            id = "anyscale",
            displayName = "Anyscale Endpoints",
            baseUrl = "https://api.endpoints.anyscale.com/v1",
            apiKeyUrl = "app.endpoints.anyscale.com",
            notes = "Ray-backed serverless open-weight LLMs.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0284C7
        ),
        ProviderPreset(
            id = "lepton",
            displayName = "Lepton AI",
            baseUrl = "https://llama3-70b.lepton.run/api/v1",
            apiKeyUrl = "dashboard.lepton.ai",
            notes = "Serverless open-weight AI endpoints by Lepton.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "friendli",
            displayName = "FriendliAI",
            baseUrl = "https://inference.friendli.ai/v1",
            apiKeyUrl = "suite.friendli.ai",
            notes = "Low-latency Friendli Engine serving Llama, Qwen & Mistral.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "lambda_cloud",
            displayName = "Lambda Inference API",
            baseUrl = "https://api.lambdalabs.com/v1",
            apiKeyUrl = "cloud.lambdalabs.com/api-keys",
            notes = "Hosted Llama, DeepSeek & Hermes on Lambda GPU cloud.",
            defaultModels = listOf("hermes-3-llama-3.1-405b-fp8"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4338CA
        ),
        ProviderPreset(
            id = "crusoe",
            displayName = "Crusoe Cloud Inference",
            baseUrl = "https://api.crusoe.ai/v1",
            apiKeyUrl = "console.crusoecloud.com",
            notes = "Clean-energy H100/H200 managed OpenAI endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF059669
        ),
        ProviderPreset(
            id = "nebius",
            displayName = "Nebius AI Studio",
            baseUrl = "https://api.studio.nebius.ai/v1",
            apiKeyUrl = "studio.nebius.ai",
            notes = "DeepSeek-R1, Qwen3 & Llama on Nebius EU GPU clusters.",
            defaultModels = listOf("deepseek-ai/DeepSeek-R1"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "parasail",
            displayName = "Parasail",
            baseUrl = "https://api.parasail.io/v1",
            apiKeyUrl = "parasail.io",
            notes = "Distributed batch & real-time open-weight inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "targon",
            displayName = "Targon (Manifold)",
            baseUrl = "https://api.targon.com/v1",
            apiKeyUrl = "targon.com",
            notes = "Bittensor-powered low-cost Llama & DeepSeek inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6366F1
        ),
        ProviderPreset(
            id = "inference_net",
            displayName = "Inference.net",
            baseUrl = "https://api.inference.net/v1",
            apiKeyUrl = "inference.net",
            notes = "Ultra-low-cost serverless open model serving.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF8B5CF6
        ),
        ProviderPreset(
            id = "ppio",
            displayName = "PPIO AI Cloud",
            baseUrl = "https://api.ppinfra.com/v3/openai",
            apiKeyUrl = "ppinfra.com",
            notes = "DeepSeek, Qwen & Llama OpenAI-compatible serverless API.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF06B6D4
        ),
        ProviderPreset(
            id = "glama",
            displayName = "Glama AI Gateway",
            baseUrl = "https://glama.ai/api/gateway/openai/v1",
            apiKeyUrl = "glama.ai/gateway",
            notes = "Unified multi-provider OpenAI proxy with observability.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEC4899
        ),
        ProviderPreset(
            id = "portkey",
            displayName = "Portkey AI Gateway",
            baseUrl = "https://api.portkey.ai/v1",
            apiKeyUrl = "app.portkey.ai",
            notes = "AI gateway routing across 200+ LLMs with fallbacks.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "helicone",
            displayName = "Helicone AI Gateway",
            baseUrl = "https://oai.helicone.ai/v1",
            apiKeyUrl = "helicone.ai",
            notes = "OpenAI-compatible proxy with caching & rate tracking.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "unify",
            displayName = "Unify AI Router",
            baseUrl = "https://api.unify.ai/v0",
            apiKeyUrl = "console.unify.ai",
            notes = "Dynamic latency/cost router across major providers.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "martian",
            displayName = "Martian Model Router",
            baseUrl = "https://withmartian.com/api/openai/v1",
            apiKeyUrl = "withmartian.com",
            notes = "Automatic prompt-complexity router across GPT, Claude & open models.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEF4444
        ),
        ProviderPreset(
            id = "notdiamond",
            displayName = "Not Diamond",
            baseUrl = "https://api.notdiamond.ai/v2",
            apiKeyUrl = "app.notdiamond.ai",
            notes = "Smart model router choosing optimal model per query.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6366F1
        ),
        ProviderPreset(
            id = "vercel_ai",
            displayName = "Vercel AI Gateway",
            baseUrl = "https://ai-gateway.vercel.sh/v1",
            apiKeyUrl = "vercel.com/ai-gateway",
            notes = "Zero-markup OpenAI/Anthropic/xAI/Google unified gateway.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF111827
        ),
        ProviderPreset(
            id = "deepinfra_eu",
            displayName = "Avian AI",
            baseUrl = "https://api.avian.io/v1",
            apiKeyUrl = "avian.io",
            notes = "Fast DeepSeek & Llama enterprise endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0284C7
        ),
        ProviderPreset(
            id = "ionos",
            displayName = "IONOS AI Model Hub",
            baseUrl = "https://openai.inference.de-txl.ionos.com/v1",
            apiKeyUrl = "cloud.ionos.com",
            notes = "GDPR-compliant German AI Model Hub.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF1D4ED8
        ),
        ProviderPreset(
            id = "ovhcloud",
            displayName = "OVHcloud AI Endpoints",
            baseUrl = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1",
            apiKeyUrl = "endpoints.ai.cloud.ovh.net",
            notes = "European serverless Mistral, Llama & Qwen endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0369A1
        ),
        ProviderPreset(
            id = "gcore",
            displayName = "Gcore Inference at Edge",
            baseUrl = "https://api.gcore.com/v1",
            apiKeyUrl = "gcore.com",
            notes = "Edge-distributed European LLM endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFF97316
        ),
        ProviderPreset(
            id = "infomaniak",
            displayName = "Infomaniak AI Tools",
            baseUrl = "https://api.infomaniak.com/1/ai/openai/v1",
            apiKeyUrl = "infomaniak.com",
            notes = "Swiss-hosted open-weight AI endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "exoscale",
            displayName = "Exoscale AI",
            baseUrl = "https://api.exoscale.com/ai/v1",
            apiKeyUrl = "portal.exoscale.com",
            notes = "Swiss cloud sovereign LLM inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFDC2626
        ),
        ProviderPreset(
            id = "berget",
            displayName = "Berget AI",
            baseUrl = "https://api.berget.ai/v1",
            apiKeyUrl = "berget.ai",
            notes = "Nordic green-energy European OpenAI endpoint.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "mancer",
            displayName = "Mancer AI",
            baseUrl = "https://neuro.mancer.tech/oai/v1",
            apiKeyUrl = "mancer.tech",
            notes = "Long-context creative & MythoMax/Goliath roleplay cloud.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF9333EA
        ),
        ProviderPreset(
            id = "infermatic",
            displayName = "Infermatic AI",
            baseUrl = "https://api.totalgpt.ai/v1",
            apiKeyUrl = "infermatic.ai",
            notes = "Flat-rate 70B+ open-weight community LLM API.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6366F1
        ),
        ProviderPreset(
            id = "arliai",
            displayName = "ArliAI",
            baseUrl = "https://api.arliai.com/v1",
            apiKeyUrl = "arliai.com",
            notes = "Low-cost creative & reasoning open models.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEC4899
        ),
        ProviderPreset(
            id = "nano_gpt",
            displayName = "NanoGPT",
            baseUrl = "https://nano-gpt.com/api/v1",
            apiKeyUrl = "nano-gpt.com/api",
            notes = "Pay-per-prompt multi-model gateway (GPT, Claude, DeepSeek, Grok).",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF3B82F6
        ),
        ProviderPreset(
            id = "poe",
            displayName = "Poe OpenAI API",
            baseUrl = "https://api.poe.com/v1",
            apiKeyUrl = "poe.com/api_key",
            notes = "Access Poe bots & frontier models via OpenAI API.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF6D28D9
        ),
        ProviderPreset(
            id = "runpod",
            displayName = "RunPod Serverless vLLM",
            baseUrl = "https://api.runpod.ai/v2/YOUR_ENDPOINT/openai/v1",
            apiKeyUrl = "runpod.io/console/user/settings",
            notes = "Custom vLLM / TGI serverless GPU endpoints on RunPod.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "modal",
            displayName = "Modal Serverless Endpoint",
            baseUrl = "https://YOUR_WORKSPACE--vllm-openai.modal.run/v1",
            apiKeyUrl = "modal.com/settings",
            notes = "Self-deployed serverless GPU inference on Modal.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "deepbrick",
            displayName = "DeepBricks",
            baseUrl = "https://api.deepbricks.ai/v1",
            apiKeyUrl = "deepbricks.ai",
            notes = "Multi-model OpenAI/Claude compatible gateway.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4F46E5
        ),
        ProviderPreset(
            id = "cometapi",
            displayName = "CometAPI",
            baseUrl = "https://api.cometapi.com/v1",
            apiKeyUrl = "cometapi.com",
            notes = "Unified aggregator for 100+ frontier chat & code models.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "naga",
            displayName = "NagaAI",
            baseUrl = "https://api.naga.ac/v1",
            apiKeyUrl = "naga.ac",
            notes = "Multi-provider API bridge with free & paid tiers.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF059669
        ),
        ProviderPreset(
            id = "electronhub",
            displayName = "ElectronHub",
            baseUrl = "https://api.electronhub.ai/v1",
            apiKeyUrl = "electronhub.ai",
            notes = "Developer sandbox gateway supporting free & pro models.",
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFF06B6D4,
            badge = "Free Tier"
        ),
        ProviderPreset(
            id = "g4f_local",
            displayName = "GPT4Free Local API",
            baseUrl = "http://localhost:1337/v1",
            apiKeyUrl = "github.com/xtekky/gpt4free",
            notes = "Self-hosted G4F OpenAI-compatible bridge.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF64748B,
            badge = "Local"
        ),
        ProviderPreset(
            id = "duckduckgo_proxy",
            displayName = "Local DuckAI Proxy",
            baseUrl = "http://localhost:8080/v1",
            apiKeyUrl = "localhost:8080",
            notes = "Local privacy proxy bridge running on device or LAN.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFFEA580C,
            badge = "Local"
        ),
        ProviderPreset(
            id = "putter_ai",
            displayName = "Puter.js Bridge",
            baseUrl = "https://api.puter.com/drivers/call",
            apiKeyUrl = "puter.com",
            notes = "Puter user-pays cloud model gateway.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "git_models_az",
            displayName = "Azure OpenAI Service",
            baseUrl = "https://YOUR_RESOURCE.openai.azure.com/openai/v1",
            apiKeyUrl = "portal.azure.com",
            notes = "Enterprise Azure OpenAI GPT deployments.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0078D4
        ),
        ProviderPreset(
            id = "vertex_openai",
            displayName = "Google Vertex AI (OpenAI)",
            baseUrl = "https://us-central1-aiplatform.googleapis.com/v1beta1/projects/PROJECT/locations/us-central1/endpoints/openapi",
            apiKeyUrl = "console.cloud.google.com/vertex-ai",
            notes = "Enterprise Gemini & Llama via Vertex OpenAI endpoint.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF4285F4
        ),
        ProviderPreset(
            id = "bedrock_gateway",
            displayName = "AWS Bedrock Gateway",
            baseUrl = "https://bedrock-runtime.us-east-1.amazonaws.com/openai/v1",
            apiKeyUrl = "console.aws.amazon.com/bedrock",
            notes = "OpenAI-compatible Bedrock Access Gateway / Mantle endpoint.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFFF9900
        ),
        ProviderPreset(
            id = "ibm_watsonx",
            displayName = "IBM watsonx.ai",
            baseUrl = "https://us-south.ml.cloud.ibm.com/ml/v1",
            apiKeyUrl = "cloud.ibm.com",
            notes = "Granite 3, Llama & Mistral on IBM watsonx.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFF0F62FE
        ),
        ProviderPreset(
            id = "oracle_oci",
            displayName = "Oracle OCI GenAI",
            baseUrl = "https://inference.generativeai.us-chicago-1.oci.oraclecloud.com/20231130",
            apiKeyUrl = "cloud.oracle.com",
            notes = "Cohere Command & Llama on Oracle Cloud.",
            category = ProviderPreset.Category.LABS,
            accentHex = 0xFFC74634
        ),
        ProviderPreset(
            id = "databricks",
            displayName = "Databricks Model Serving",
            baseUrl = "https://YOUR_WORKSPACE.cloud.databricks.com/serving-endpoints",
            apiKeyUrl = "databricks.com",
            notes = "DBRX & Mosaic AI Foundation Model APIs.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFFF3621
        ),
        ProviderPreset(
            id = "snowflake_cortex",
            displayName = "Snowflake Cortex REST",
            baseUrl = "https://YOUR_ACCOUNT.snowflakecomputing.com/api/v2/cortex/inference",
            apiKeyUrl = "app.snowflake.com",
            notes = "Arctic, Claude & Llama hosted inside Snowflake Cortex.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF29B5E8
        ),
        ProviderPreset(
            id = "digitalocean_genai",
            displayName = "DigitalOcean GenAI",
            baseUrl = "https://inference.do-ai.run/v1",
            apiKeyUrl = "cloud.digitalocean.com",
            notes = "Serverless gradient & open-weight model inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0080FF
        ),
        ProviderPreset(
            id = "heroku_ai",
            displayName = "Heroku Managed Inference",
            baseUrl = "https://us.inference.heroku.com/v1",
            apiKeyUrl = "dashboard.heroku.com",
            notes = "Heroku managed Claude & Nova inference endpoint.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF79589F
        ),
        ProviderPreset(
            id = "vultr_inference",
            displayName = "Vultr Serverless Inference",
            baseUrl = "https://api.vultrinference.com/v1",
            apiKeyUrl = "my.vultr.com",
            notes = "OpenAI-compatible cloud inference on Vultr GPUs.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF007BFC
        ),
        ProviderPreset(
            id = "linode_akamai",
            displayName = "Akamai / Linode AI",
            baseUrl = "https://api.linode.com/v4/inference",
            apiKeyUrl = "cloud.linode.com",
            notes = "Self-managed vLLM cluster endpoint.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF02B159
        ),
        ProviderPreset(
            id = "cirrascale",
            displayName = "Cirrascale AI Cloud",
            baseUrl = "https://aiserving.cirrascale.com/v1",
            apiKeyUrl = "cirrascale.com",
            notes = "Dedicated bare-metal open model inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "tensorwave",
            displayName = "TensorWave MI300X",
            baseUrl = "https://api.tensorwave.com/v1",
            apiKeyUrl = "tensorwave.com",
            notes = "AMD MI300X high-VRAM LLM cloud endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFFEF4444
        ),
        ProviderPreset(
            id = "coreweave",
            displayName = "CoreWeave Inference",
            baseUrl = "https://inference.coreweave.com/v1",
            apiKeyUrl = "cloud.coreweave.com",
            notes = "Dedicated Kubernetes H100 vLLM endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "deepcompute",
            displayName = "GMI Cloud Inference",
            baseUrl = "https://api.gmi-serving.com/v1",
            apiKeyUrl = "gmicloud.ai",
            notes = "High-throughput DeepSeek & Qwen H200 endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF4F46E5
        ),
        ProviderPreset(
            id = "sf_compute",
            displayName = "SF Compute",
            baseUrl = "https://api.sfcompute.com/v1",
            apiKeyUrl = "sfcompute.com",
            notes = "Spot-cluster OpenAI-compatible inference.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0F172A
        ),
        ProviderPreset(
            id = "hyperstack",
            displayName = "Hyperstack AI",
            baseUrl = "https://console.hyperstack.cloud/api/v1",
            apiKeyUrl = "console.hyperstack.cloud",
            notes = "European NVIDIA GPU endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF7C3AED
        ),
        ProviderPreset(
            id = "predibase",
            displayName = "Predibase LoRAX",
            baseUrl = "https://serving.app.predibase.com/v1",
            apiKeyUrl = "app.predibase.com",
            notes = "Hot-swapped LoRA fine-tuned model endpoints.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF0EA5E9
        ),
        ProviderPreset(
            id = "bento_cloud",
            displayName = "BentoCloud OpenLLM",
            baseUrl = "https://cloud.bentoml.com/v1",
            apiKeyUrl = "cloud.bentoml.com",
            notes = "OpenLLM serverless deployments on BentoCloud.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF111827
        ),
        ProviderPreset(
            id = "voyage_ai",
            displayName = "Voyage AI",
            baseUrl = "https://api.voyageai.com/v1",
            apiKeyUrl = "dash.voyageai.com",
            notes = "Embeddings & reranking OpenAI-compatible endpoint.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF10B981
        ),
        ProviderPreset(
            id = "jina_ai",
            displayName = "Jina AI Search & Reader",
            baseUrl = "https://deepsearch.jina.ai/v1",
            apiKeyUrl = "jina.ai/api-dashboard",
            notes = "Jina DeepSearch OpenAI-compatible research endpoint.",
            defaultModels = listOf("jina-deepsearch-v1"),
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF06B6D4
        ),
        ProviderPreset(
            id = "tavily_ai",
            displayName = "LlamaIndex / Proxy Endpoint",
            baseUrl = "https://api.cloud.llamaindex.ai/v1",
            apiKeyUrl = "cloud.llamaindex.ai",
            notes = "LlamaCloud document-grounded OpenAI endpoint.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF8B5CF6
        ),
        ProviderPreset(
            id = "dify_cloud",
            displayName = "Dify Workflow API",
            baseUrl = "https://api.dify.ai/v1",
            apiKeyUrl = "cloud.dify.ai",
            notes = "Connect custom Dify agents & RAG workflows.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF2563EB
        ),
        ProviderPreset(
            id = "fastgpt",
            displayName = "FastGPT OpenAI API",
            baseUrl = "https://api.fastgpt.in/api/v1",
            apiKeyUrl = "fastgpt.in",
            notes = "Knowledge-base backed FastGPT OpenAI bridge.",
            category = ProviderPreset.Category.FAST_CLOUD,
            accentHex = 0xFF3B82F6
        ),
        ProviderPreset(
            id = "oneapi",
            displayName = "OneAPI / NewAPI Gateway",
            baseUrl = "http://localhost:3000/v1",
            apiKeyUrl = "github.com/songquanpeng/one-api",
            notes = "Self-hosted OneAPI / NewAPI multi-key aggregator.",
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF059669
        ),
        ProviderPreset(
            id = "litellm_proxy",
            displayName = "LiteLLM Proxy",
            baseUrl = "http://localhost:4000/v1",
            apiKeyUrl = "docs.litellm.ai",
            notes = "Self-hosted LiteLLM OpenAI gateway unifying 100+ LLMs.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF10B981,
            badge = "Local"
        ),
        ProviderPreset(
            id = "llamacpp_server",
            displayName = "llama.cpp Server",
            baseUrl = "http://localhost:8080/v1",
            apiKeyUrl = "github.com/ggml-org/llama.cpp",
            notes = "Local llama-server HTTP OpenAI endpoint (Termux/LAN).",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF475569,
            badge = "Local"
        ),
        ProviderPreset(
            id = "koboldcpp",
            displayName = "KoboldCpp",
            baseUrl = "http://localhost:5001/v1",
            apiKeyUrl = "github.com/LostRuins/koboldcpp",
            notes = "Local KoboldCpp OpenAI-compatible GGUF server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF7C3AED,
            badge = "Local"
        ),
        ProviderPreset(
            id = "jan_local",
            displayName = "Jan Desktop / Local",
            baseUrl = "http://localhost:1337/v1",
            apiKeyUrl = "jan.ai",
            notes = "Local Jan open-source ChatGPT server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF3B82F6,
            badge = "Local"
        ),
        ProviderPreset(
            id = "localai",
            displayName = "LocalAI Server",
            baseUrl = "http://localhost:8080/v1",
            apiKeyUrl = "localai.io",
            notes = "Self-hosted LocalAI drop-in OpenAI replacement.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF0EA5E9,
            badge = "Local"
        ),
        ProviderPreset(
            id = "gpt4all_local",
            displayName = "GPT4All API Server",
            baseUrl = "http://localhost:4891/v1",
            apiKeyUrl = "nomic.ai/gpt4all",
            notes = "Local GPT4All desktop OpenAI API server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF10B981,
            badge = "Local"
        ),
        ProviderPreset(
            id = "xinference",
            displayName = "Xorbits Inference (Xinference)",
            baseUrl = "http://localhost:9997/v1",
            apiKeyUrl = "inference.readthedocs.io",
            notes = "Distributed local open LLM/VLM serving via Xinference.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFFF59E0B,
            badge = "Local"
        ),
        ProviderPreset(
            id = "sglang_local",
            displayName = "SGLang Server",
            baseUrl = "http://localhost:30000/v1",
            apiKeyUrl = "sgl-project.github.io",
            notes = "RadixAttention SGLang high-speed OpenAI endpoint.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF6366F1,
            badge = "Local"
        ),
        ProviderPreset(
            id = "exo_cluster",
            displayName = "Exo Distributed Cluster",
            baseUrl = "http://localhost:52415/v1",
            apiKeyUrl = "github.com/exo-explore/exo",
            notes = "Run huge models distributed across home devices.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFFEC4899,
            badge = "Local"
        ),
        ProviderPreset(
            id = "mlx_lm",
            displayName = "Apple MLX LM Server",
            baseUrl = "http://192.168.1.10:8080/v1",
            apiKeyUrl = "github.com/ml-explore/mlx-examples",
            notes = "Local Mac Apple Silicon MLX inference on LAN.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF111827,
            badge = "LAN"
        ),
        ProviderPreset(
            id = "textgen_webui",
            displayName = "Oobabooga text-gen-webui",
            baseUrl = "http://localhost:5000/v1",
            apiKeyUrl = "github.com/oobabooga/text-generation-webui",
            notes = "Local Gradio webui `--api` OpenAI extension endpoint.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF8B5CF6,
            badge = "Local"
        ),
        ProviderPreset(
            id = "tabbyapi",
            displayName = "TabbyAPI (ExLlamaV2)",
            baseUrl = "http://localhost:5000/v1",
            apiKeyUrl = "github.com/theroyallab/tabbyAPI",
            notes = "Fast ExLlamaV2 quantized local server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFFF97316,
            badge = "Local"
        ),
        ProviderPreset(
            id = "aphrodite",
            displayName = "Aphrodite Engine",
            baseUrl = "http://localhost:2242/v1",
            apiKeyUrl = "github.com/PygmalionAI/aphrodite-engine",
            notes = "High-throughput continuous-batching local engine.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFFE11D48,
            badge = "Local"
        ),
        ProviderPreset(
            id = "ramalama",
            displayName = "RamaLama",
            baseUrl = "http://localhost:8080/v1",
            apiKeyUrl = "github.com/containers/ramalama",
            notes = "Containerized OCI-backed local AI server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF0EA5E9,
            badge = "Local"
        ),
        ProviderPreset(
            id = "triton_tensorrt",
            displayName = "NVIDIA Triton / TensorRT-LLM",
            baseUrl = "http://localhost:8000/v1",
            apiKeyUrl = "developer.nvidia.com/tensorrt",
            notes = "Self-hosted TensorRT-LLM OpenAI frontend.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF76B900,
            badge = "Local"
        ),
        ProviderPreset(
            id = "msty_local",
            displayName = "Msty Local AI",
            baseUrl = "http://localhost:10000/v1",
            apiKeyUrl = "msty.app",
            notes = "Local Msty multi-model desktop bridge.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF6366F1,
            badge = "Local"
        ),
        ProviderPreset(
            id = "anythingllm",
            displayName = "AnythingLLM API",
            baseUrl = "http://localhost:3001/api/v1/openai",
            apiKeyUrl = "anythingllm.com",
            notes = "Connect local AnythingLLM workspaces & RAG.",
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF3B82F6,
            badge = "Local"
        ),
        ProviderPreset(
            id = "open_webui",
            displayName = "Open WebUI Bridge",
            baseUrl = "http://localhost:3000/api",
            apiKeyUrl = "openwebui.com",
            notes = "Self-hosted Open WebUI OpenAI-compatible bridge.",
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF1F2937,
            badge = "Local"
        ),
        ProviderPreset(
            id = "termux_proot_local",
            displayName = "Termux On-Device Server",
            baseUrl = "http://127.0.0.1:8080/v1",
            apiKeyUrl = "termux.dev",
            notes = "Connect a llama.cpp or Ollama daemon running inside Termux shell.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF10B981,
            badge = "Termux"
        ),
        ProviderPreset(
            id = "lan_workstation",
            displayName = "LAN GPU Workstation",
            baseUrl = "http://192.168.1.100:11434/v1",
            apiKeyUrl = "local-lan",
            notes = "Home PC / GPU rig running Ollama, vLLM or LM Studio on LAN.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF0EA5E9,
            badge = "LAN"
        ),
        ProviderPreset(
            id = "ollama",
            displayName = "Ollama (Local)",
            baseUrl = "http://localhost:11434/v1",
            apiKeyUrl = "ollama.com",
            notes = "Local Ollama server on device or LAN. No API key needed.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF64748B,
            badge = "Local"
        ),
        ProviderPreset(
            id = "lmstudio",
            displayName = "LM Studio",
            baseUrl = "http://localhost:1234/v1",
            apiKeyUrl = "lmstudio.ai",
            notes = "Local LM Studio OpenAI server on port 1234.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF0EA5E9,
            badge = "Local"
        ),
        ProviderPreset(
            id = "vllm",
            displayName = "vLLM / Local Server",
            baseUrl = "http://localhost:8000/v1",
            apiKeyUrl = "docs.vllm.ai",
            notes = "Self-hosted vLLM, SGLang, TabbyAPI or llama-server.",
            requiresApiKey = false,
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF6366F1,
            badge = "Local"
        ),
        ProviderPreset(
            id = "custom",
            displayName = "Custom Endpoint",
            baseUrl = "",
            apiKeyUrl = "",
            notes = "Any OpenAI-compatible URL, headers & model list.",
            category = ProviderPreset.Category.LOCAL_CUSTOM,
            accentHex = 0xFF6B7280
        )
    )

    private val BY_ID: Map<String, ProviderPreset> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ALL.associateBy { it.id }
    }

    private val BY_CATEGORY: Map<ProviderPreset.Category, List<ProviderPreset>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ALL.groupBy { it.category }
    }

    private val SEARCH_ENTRIES: List<PresetSearchEntry> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ALL.map { preset ->
            PresetSearchEntry(
                preset = preset,
                searchBlobLower = buildString(96) {
                    append(preset.displayName.lowercase())
                    append('\n')
                    append(preset.id.lowercase())
                    append('\n')
                    append(preset.notes.lowercase())
                    append('\n')
                    append(preset.baseUrl.lowercase())
                },
                badgeLower = preset.badge?.lowercase().orEmpty(),
                normalizedBaseUrl = preset.baseUrl.lowercase().trimEnd('/')
            )
        }
    }

    private val SEARCH_ENTRIES_BY_CATEGORY: Map<ProviderPreset.Category, List<PresetSearchEntry>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        SEARCH_ENTRIES.groupBy { it.preset.category }
    }

    fun byId(id: String?): ProviderPreset? = id?.let(BY_ID::get)

    fun byCategory(category: ProviderPreset.Category?): List<ProviderPreset> =
        if (category == null) ALL else BY_CATEGORY[category].orEmpty()

    /**
     * Filters [ALL] presets against pre-lowercased category and search indexes without allocating
     * per-item lowercase strings during typing or scrolling.
     */
    fun search(
        query: String,
        category: ProviderPreset.Category? = null,
        includeBadge: Boolean = false
    ): List<ProviderPreset> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return byCategory(category)
        val pool = if (category == null) {
            SEARCH_ENTRIES
        } else {
            SEARCH_ENTRIES_BY_CATEGORY[category].orEmpty()
        }
        val out = ArrayList<ProviderPreset>(pool.size.coerceAtMost(32))
        for (entry in pool) {
            if (entry.searchBlobLower.contains(trimmed) ||
                (includeBadge && entry.badgeLower.contains(trimmed))
            ) {
                out.add(entry.preset)
            }
        }
        return out
    }

    /** Returns the first catalog preset whose normalized non-empty baseUrl is a prefix of [baseUrl]. */
    fun findByBaseUrlPrefix(baseUrl: String): ProviderPreset? {
        val lowerUrl = baseUrl.lowercase()
        if (lowerUrl.isBlank()) return null
        for (entry in SEARCH_ENTRIES) {
            val base = entry.normalizedBaseUrl
            if (base.isNotEmpty() && lowerUrl.startsWith(base)) {
                return entry.preset
            }
        }
        return null
    }
}
