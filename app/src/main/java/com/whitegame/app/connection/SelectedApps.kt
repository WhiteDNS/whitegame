package com.whitegame.app.connection

/** Keep an empty or invalid explicit selection from turning into Android's default all-app VPN. */
internal fun selectedVpnPackages(apps: Collection<String>, ownPackage: String, includeOwn: Boolean): Set<String> {
    val selected = apps.filterTo(linkedSetOf()) { it.isNotBlank() && it != ownPackage }
    require(selected.isNotEmpty()) { "Choose at least one installed app." }
    if (includeOwn) selected.add(ownPackage)
    return selected
}
