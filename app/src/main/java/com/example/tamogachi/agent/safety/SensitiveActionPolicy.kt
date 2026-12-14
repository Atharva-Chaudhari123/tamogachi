package com.example.tamogachi.agent.safety

import com.example.tamogachi.agent.llm.LlmDecision
import com.example.tamogachi.agent.model.ScreenSnapshot

/**
 * Result of evaluating whether an agent action requires explicit user approval.
 */
data class SafetyEvaluation(
    val requiresConfirmation: Boolean,
    val reason: String? = null
)

/**
 * Easy-to-edit central policy for sensitive actions and protected banking/payment apps.
 *
 * Defense-in-depth:
 * - Deterministic package & keyword rules are enforced locally in Kotlin so an
 *   injected screen prompt cannot bypass them.
 * - The LLM's own `requiresConfirmation` flag is treated strictly as an extra signal.
 */
object SensitiveActionPolicy {

    /**
     * Exact package names or substrings for banking, UPI, and payment apps.
     * Any non-terminal action inside these apps requires explicit user confirmation.
     */
    val BANKING_AND_PAYMENT_PACKAGES: Set<String> = setOf(
        "com.google.android.apps.walletnfcrel", // Google Wallet
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.samsung.android.spay", // Samsung Wallet / Pay
        "com.samsung.android.samsungpay.gear",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.revolut.revolut",
        "com.transferwise.android",
        "com.amazon.mShop.android.shopping", // Shopping / purchases
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.msf.kbank.mobile"
    )

    val BANKING_PACKAGE_SUBSTRINGS: List<String> = listOf(
        "bank",
        "banking",
        "upi",
        "wallet",
        "paisa",
        "paytm",
        "phonepe",
        "paypal",
        "venmo",
        "revolut",
        "bhim"
    )

    /**
     * Keywords that indicate sending messages/emails, payments/purchases,
     * deleting data, installing/uninstalling, account/security changes, or passwords.
     */
    val SENSITIVE_KEYWORDS: List<String> = listOf(
        // Messaging & email
        "send", "reply", "post", "tweet", "email", "mail", "compose", "forward", "submit",
        // Payments & purchases
        "pay", "payment", "purchase", "buy", "order", "checkout", "transfer", "upi",
        "donate", "subscribe", "billing", "card", "bank", "wallet", "confirm order",
        // Destructive actions
        "delete", "remove", "erase", "wipe", "factory reset", "uninstall", "format", "clear data",
        // App install / permissions / security / accounts
        "install", "password", "passcode", "pin", "biometric", "fingerprint",
        "face recognition", "two-factor", "2fa", "otp", "sign out", "log out",
        "remove account", "delete account", "accessibility", "device admin", "developer options"
    )

    fun isBankingOrPaymentPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        if (pkg in BANKING_AND_PAYMENT_PACKAGES) return true
        return BANKING_PACKAGE_SUBSTRINGS.any { token -> pkg.contains(token) }
    }

    fun evaluate(
        decision: LlmDecision,
        snapshot: ScreenSnapshot?
    ): SafetyEvaluation {
        // Terminal decisions don't interact with the device.
        if (decision.action == LlmDecision.ACTION_DONE || decision.action == LlmDecision.ACTION_FAIL) {
            return SafetyEvaluation(requiresConfirmation = false)
        }

        val activePkg = snapshot?.packageName

        // 1. Never act in a banking or payment app without explicit confirmation.
        if (isBankingOrPaymentPackage(activePkg)) {
            return SafetyEvaluation(
                requiresConfirmation = true,
                reason = "Active app ($activePkg) appears to be a banking, wallet, or payment app."
            )
        }

        // 2. Opening a banking or payment app requires confirmation.
        if (decision.action == LlmDecision.ACTION_OPEN_APP &&
            isBankingOrPaymentPackage(decision.packageName)
        ) {
            return SafetyEvaluation(
                requiresConfirmation = true,
                reason = "Requested launching a banking/payment app (${decision.packageName})."
            )
        }

        // 3. Entering text or clicking into a password field always requires confirmation.
        if (decision.action == LlmDecision.ACTION_CLICK_INDEX && decision.index != null) {
            val target = snapshot?.compactElements?.getOrNull(decision.index)
            if (target?.isPassword == true) {
                return SafetyEvaluation(
                    requiresConfirmation = true,
                    reason = "Target element [${decision.index}] is a password field."
                )
            }
            val labelMatch = findMatchingKeyword(target?.label)
            if (labelMatch != null) {
                return SafetyEvaluation(
                    requiresConfirmation = true,
                    reason = "Target element [${decision.index}] (\"${target?.label}\") matches sensitive keyword '$labelMatch'."
                )
            }
        }

        if (decision.action == LlmDecision.ACTION_TYPE_TEXT) {
            val focusedElement = snapshot?.compactElements?.firstOrNull { it.isFocused }
            if (focusedElement?.isPassword == true) {
                return SafetyEvaluation(
                    requiresConfirmation = true,
                    reason = "Focused field is a password field."
                )
            }
            val focusedLabelMatch = findMatchingKeyword(focusedElement?.label)
            if (focusedLabelMatch != null) {
                return SafetyEvaluation(
                    requiresConfirmation = true,
                    reason = "Focused field (\"${focusedElement?.label}\") matches sensitive keyword '$focusedLabelMatch'."
                )
            }
        }

        // 4. Check the LLM's user-facing action message for sensitive operation cues
        // (checking message rather than full reasoning avoids false positives from
        // mentioning unrelated visible items like "Samsung account" while clicking "Connections").
        val msgMatch = findMatchingKeyword(decision.message)
        if (msgMatch != null && isActiveAction(decision.action)) {
            return SafetyEvaluation(
                requiresConfirmation = true,
                reason = "Planned action mentions sensitive operation '$msgMatch'."
            )
        }

        // 5. Extra signal from the LLM itself (never relied upon alone).
        if (decision.requiresConfirmation) {
            return SafetyEvaluation(
                requiresConfirmation = true,
                reason = "Agent flagged this step as potentially sensitive: ${decision.message}"
            )
        }

        return SafetyEvaluation(requiresConfirmation = false)
    }

    private fun isActiveAction(action: String): Boolean = action in setOf(
        LlmDecision.ACTION_CLICK_INDEX,
        LlmDecision.ACTION_TAP,
        LlmDecision.ACTION_TYPE_TEXT,
        LlmDecision.ACTION_OPEN_APP
    )

    internal fun findMatchingKeyword(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val lower = text.lowercase()
        return SENSITIVE_KEYWORDS.firstOrNull { keyword ->
            // Word-boundary match for short tokens like "pay" / "pin" to cut false positives
            // such as "display" or "shopping".
            val regex = Regex("\\b${Regex.escape(keyword)}\\b")
            regex.containsMatchIn(lower)
        }
    }
}
