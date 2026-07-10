package com.gptoverlaybar.gateway

object GptSelectors {
    const val INPUT = "#prompt-textarea, [data-testid='prompt-textarea'], div[contenteditable='true'], .ProseMirror"
    const val SEND = "button[data-testid='send-button'], button[data-testid='composer-submit-button'], button[data-testid='composer-send-button'], button[aria-label='Send prompt'], button[aria-label='Send message'], button[aria-label='Send']"
}
