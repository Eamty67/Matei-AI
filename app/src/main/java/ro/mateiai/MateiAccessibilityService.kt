package ro.atenaai

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Serviciu opțional, activat manual din Setările Android de către utilizator.
 * Oferă Matei posibilitatea de a observa interfața aplicațiilor atunci când
 * utilizatorul îi acordă explicit acest acces. Nu apasă automat butoane și
 * nu trimite mesaje fără o comandă/confirmare explicită.
 */
class MateiAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Evenimentele sunt disponibile pentru comenzile de accesibilitate
        // care vor fi autorizate explicit de utilizator.
    }

    override fun onInterrupt() {
        // Nu există o acțiune în curs care să necesite întrerupere.
    }
}
