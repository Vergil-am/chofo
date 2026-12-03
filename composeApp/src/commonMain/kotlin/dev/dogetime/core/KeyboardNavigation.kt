package dev.dogetime.core

/**
 * A keyboard is how this platform is driven, next to the mouse (desktop): the arrow keys move the
 * focus, and focused elements show it while the keyboard is in use. TVs have this through
 * [isTelevision]; phones and tablets are driven by touch.
 */
expect val hasKeyboardNavigation: Boolean
