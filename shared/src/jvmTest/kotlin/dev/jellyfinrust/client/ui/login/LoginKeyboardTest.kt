package dev.jellyfinrust.client.ui.login

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import kotlin.test.Test
import kotlin.test.assertEquals

class LoginKeyboardTest {
    @Test
    fun theServerFieldIsAnAddressTheKeyboardMustLeaveAlone() {
        assertEquals(KeyboardType.Uri, ServerKeyboard.keyboardType)
        assertEquals(KeyboardCapitalization.None, ServerKeyboard.capitalization)
        assertEquals(false, ServerKeyboard.autoCorrectEnabled)
        assertEquals(ImeAction.Next, ServerKeyboard.imeAction)
    }

    @Test
    fun theUsernameIsNeitherCorrectedNorCapitalised() {
        // The email variation is what keyboards do not suggest words for ("admin" became "administration").
        assertEquals(KeyboardType.Email, UsernameKeyboard.keyboardType)
        assertEquals(KeyboardCapitalization.None, UsernameKeyboard.capitalization)
        assertEquals(false, UsernameKeyboard.autoCorrectEnabled)
        assertEquals(ImeAction.Next, UsernameKeyboard.imeAction)
    }
}
