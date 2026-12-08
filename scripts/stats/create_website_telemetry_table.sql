-- Creates the BigQuery table for cookieless first-party website telemetry events
-- emitted by website/website-telemetry.js -> POST /v1/telemetry/track (event = "Website Event").
--
-- The table includes `received_at` so scripts/stats/cleanup_old_telemetry.py automatically
-- enforces the 365-day retention policy documented in website/privacy.html.
--
-- Run once in BigQuery Console or via:
--   bq query --use_legacy_sql=false < scripts/stats/create_website_telemetry_table.sql

CREATE TABLE IF NOT EXISTS `freerouting-analytics.freerouting_application.website_event` (
  id STRING,
  received_at TIMESTAMP,
  sent_at TIMESTAMP,
  original_timestamp STRING,
  timestamp TIMESTAMP,
  loaded_at TIMESTAMP,
  uuid_ts TIMESTAMP,
  user_id STRING,
  anonymous_id STRING,
  event STRING,
  event_text STRING,
  context_library_name STRING,
  context_library_version STRING,

  -- Website event properties (all cookieless, zero-PII)
  event_action STRING,
  page_path STRING,
  referrer_host STRING,
  utm_source STRING,
  utm_medium STRING,
  utm_campaign STRING,
  browser_language STRING,
  selected_language STRING,
  viewport_bucket STRING,
  tab_name STRING,
  tier_id STRING,
  frequency STRING,
  amount_usd STRING,
  payment_channel STRING,
  element_id STRING
)
PARTITION BY DATE(received_at)
CLUSTER BY event_action, page_path, utm_source
OPTIONS (
  description = 'Cookieless, anonymous website funnel events from freerouting.app (365-day retention).'
);
