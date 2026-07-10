package com.gptoverlaybar.gateway

interface PromptGateway { fun openPanel(); suspend fun send(prompt: String, imageBase64: String?) }

data class GatewayResponse(
    val text: String,
    val assistantCount: Int,
    val completion: GatewayCompletion,
    val html: String? = null,
)

enum class GatewayCompletion { ACTIONS_READY, TEXT_STABLE }

interface ResponsePromptGateway {
    suspend fun query(
        prompt: String,
        imageBase64: String?,
        timeoutMs: Long = 300_000L,
    ): GatewayResponse
}

class GatewayResponseTimeoutException(
    val partialResponse: String,
) : IllegalStateException("ChatGPT 응답 완료를 제한 시간 안에 확인하지 못했습니다.")

interface GatewayController : PromptGateway, ResponsePromptGateway {
    fun closePanel()
    fun checkSelectors()
    fun destroy()
}
