# Volcanic Mine Solo

A RuneLite plugin for solo Volcanic Mine: a live probability that the mine collapses, and advice on
fixes, vent checks and cap flips that maximizes expected XP per hour.

Work in progress. The plugin currently only logs Volcanic Mine varbit changes at debug level.

## Development

Requires JDK 11 (Eclipse Temurin). From IntelliJ, run the `run` Gradle task in `build.gradle`; or
from a terminal:

    ./gradlew run

This starts a development RuneLite client with `--developer-mode --debug` and the plugin loaded. Log
in through the Jagex account panel in the client's sidebar
(https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).
