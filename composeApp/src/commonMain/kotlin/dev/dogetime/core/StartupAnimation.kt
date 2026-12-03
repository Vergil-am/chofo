package dev.dogetime.core

/**
 * The system already plays the logo's animation as the app starts (Android 12+ splash screen), so
 * the app mustn't play it again.
 */
expect val systemPlaysStartupAnimation: Boolean
