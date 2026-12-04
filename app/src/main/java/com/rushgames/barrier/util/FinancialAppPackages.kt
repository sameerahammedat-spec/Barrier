package com.rushgames.barrier.util

/**
 * Financial apps are excluded from Barrier's session enforcement by default.
 *
 * This is a behavioral safeguard only. It does not hide Barrier's enabled
 * Accessibility service from applications that inspect system-wide services.
 *
 * Package IDs are maintained as explicit entries; users can review and change
 * the active exclusion set in Settings.
 */
object FinancialAppPackages {
    val displayNames: Map<String, String> = linkedMapOf(
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "com.phonepe.app" to "PhonePe",
        "net.one97.paytm" to "Paytm",
        "in.org.npci.upiapp" to "BHIM",
        "in.amazon.mShop.android.shopping" to "Amazon Pay",
        "com.csam.icici.bank.imobile" to "ICICI iMobile",
        "com.sbi.upi" to "SBI UPI",
        "com.icicibank.pockets" to "ICICI Pockets",
        "com.axis.mobile" to "Axis Mobile",
        "com.upi.axispay" to "Axis Pay",
        "com.bankofbaroda.upi" to "Bank of Baroda UPI",
        "com.IndianBank.IndOASIS" to "Indian Bank IndOASIS",
        "com.snapwork.hdfc" to "HDFC (Snapwork)",
        "com.enstage.wibmo.hdfc" to "HDFC (Wibmo)"
    )

    val defaultPackages: Set<String> = displayNames.keys
}
