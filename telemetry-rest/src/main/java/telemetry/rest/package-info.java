/**
 * JAX-RS whiteboard adapter of the telemetry backend (ADR 0004, 0009, 0011).
 *
 * <p>Resources are thin: they parse the transport (path, query, JSON tree), call an api service and map the
 * result to the wire format. Errors are mapped in one place: every api exception and every REST-level problem
 * becomes an RFC 9457 {@code application/problem+json} response. This package is private to the bundle; it
 * depends on {@code telemetry.api} only.
 */
package telemetry.rest;
