/**
 * Charger simulator (ADR 0012): one simulated EV charger per process. It measures every 5 minutes, buffers the
 * samples in a crash-safe local store, pushes them to the telemetry REST API with ADR 0004 response handling and
 * full-jitter backoff, and injects the messiness listed in ADR 0012 according to its profile.
 */
package telemetry.simulator;
