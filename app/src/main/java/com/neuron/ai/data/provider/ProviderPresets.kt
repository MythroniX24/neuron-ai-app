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
            displayName = "OpenCode Free",
            baseUrl = "https://opencode.ai/inference/v1",
            apiKeyUrl = "opencode.ai",
            notes = "OpenCode inference gateway for coding & assistant models.",
            defaultModels = listOf("deepseek-chat", "qwen-2.5-coder"),
            requiresApiKey = false,
            category = ProviderPreset.Category.OAUTH_FREE,
            accentHex = 0xFF8B5CF6,
            badge = "Free"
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

        // ---- Local & Self-Hosted --------------------------------------------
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

    fun byId(id: String?): ProviderPreset? = ALL.firstOrNull { it.id == id }
}
