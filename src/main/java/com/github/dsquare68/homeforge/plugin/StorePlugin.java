package com.github.dsquare68.homeforge.plugin;

/**
 * One entry of the plugin store's {@code plugins.json}:
 *
 * <pre>{@code
 * {
 *   "plugins": [
 *     {
 *       "id": "gym",
 *       "name": "Gym Tracker",
 *       "version": "1.0.0",
 *       "description": "Workout history and personal records",
 *       "jar": "/plugins/gym-1.0.0.jar",
 *       "sha256": "9f86d08188...<64 hex chars>"
 *     }
 *   ]
 * }
 * }</pre>
 *
 * <p>{@code jar} is relative to {@code hub.plugin-store.url} (or an absolute
 * URL on the same origin). {@code sha256} is required: a download whose hash
 * does not match is discarded.
 */
public record StorePlugin(
        String id,
        String name,
        String version,
        String description,
        String jar,
        String sha256
) {
}
