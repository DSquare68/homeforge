# Android data entry: schema-driven forms

Role of this repo: **the base app** (platform). It owns the plugin registry, auth, and the
generic data entry API used by the Android app and by the web insert form.
Related repos: `Home Android` (client), `gym` (example plugin), `homeforge-api` (SPI, where the new
interface below belongs).

## Decision

Plugins stay server-side only. Each plugin that supports quick data entry publishes a **form schema**.
The Android app renders forms from it, so no plugin code is needed on the phone.
The same schema can generate the Vaadin insert form, so web insert needs no per-plugin form code.

## SPI addition (in `homeforge-api`)

```java
public interface DataEntryProvider {          // optional extension, next to HubPlugin
    int schemaVersion();
    List<FieldDef> fields();                  // the form
    void validate(Map<String, Object> values) throws ValidationException;
    void save(UUID entryId, Instant occurredAt, Map<String, Object> values, HubUser user);
    List<EntrySummary> recent(HubUser user, Instant from, Instant to);
}

public record FieldDef(String name, String label, FieldType type, boolean required,
                       Double min, Double max, List<Option> options, String optionsUrl,
                       List<FieldDef> children /* for GROUP */) {}

public enum FieldType { TEXT, NUMBER, INTEGER, BOOLEAN, DATE, TIME, DURATION,
                        CHOICE, MULTI_CHOICE, RATING, LOOKUP, GROUP }
```

Keep the field types a small, fixed set. Adding a type means updating the Android renderer,
so old app versions must ignore unknown types safely.

## REST API (in this app, under `/api`, token auth for mobile)

- `GET  /api/plugins` -> enabled plugins that implement `DataEntryProvider`: id, name, icon, schemaVersion, fields
- `POST /api/plugins/{id}/entries` -> body `{ id: uuid, occurredAt, schemaVersion, values }`.
  The platform checks auth, calls `validate()`, then `save()`. Same `id` twice = return 200, do nothing (idempotent).
  Validation error -> 422 with per-field messages.
- `GET  /api/plugins/{id}/entries?from=&to=` -> `recent()`
- `GET  /api/plugins/{id}/options/{field}` -> values for LOOKUP fields (e.g. exercise names)

## Storage

Each plugin keeps writing to its own schema (as today), so reporting in plugin views stays typed SQL.
The platform only needs a small `entry_log(id uuid pk, plugin_id, user_id, received_at)` table
for idempotency.

## Web insert

A generic Vaadin `SchemaForm` component builds a form from `fields()` and posts through the same
service as the REST endpoint. Plugins can still ship their own custom views for display.
