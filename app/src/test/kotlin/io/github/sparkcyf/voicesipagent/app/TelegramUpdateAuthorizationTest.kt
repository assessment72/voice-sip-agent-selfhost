package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramUpdateAuthorizationTest {
    private val admin = 777_000_111L

    private fun update(
        sender: Long = admin, chat: Long = admin, private: Boolean = true,
        callback: Boolean = false,
    ) = TelegramBotClient.Incoming(
        updateId = 1, senderId = sender, chatId = chat, privateChat = private,
        text = if (callback) "" else "/panel",
        callbackQueryId = if (callback) "cb1" else null,
        callbackData = if (callback) "voicx:home" else null,
    )

    @Test fun adminPrivateMessageAndCallbackAreAccepted() {
        assertTrue(TelegramUpdateAuthorization.isAuthorized(update(), admin))
        assertTrue(TelegramUpdateAuthorization.isAuthorized(update(callback = true), admin))
    }

    @Test fun otherSendersAreRejectedForMessagesAndCallbacks() {
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(sender = 5), admin))
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(sender = 5, callback = true), admin))
    }

    @Test fun groupChatsAreRejectedEvenFromTheAdmin() {
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(chat = -100123, private = false), admin))
    }

    @Test fun adminSenderInSomeoneElsesChatIsRejected() {
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(chat = 999), admin))
    }

    @Test fun unconfiguredAdminRejectsEverything() {
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(sender = 0, chat = 0), 0L))
        assertFalse(TelegramUpdateAuthorization.isAuthorized(update(), -1L))
    }
}
