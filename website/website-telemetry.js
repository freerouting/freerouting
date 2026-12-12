/**
 * Cookieless, stateless first-party website telemetry for freerouting.app.
 *
 * Sends anonymous, aggregate usage events (page path, referrer host, UTM campaign
 * tags, browser language, viewport bucket, and donation/CTA clicks) to
 * https://api.freerouting.app/v1/telemetry/track -> BigQuery table `website_event`.
 *
 * Privacy invariants:
 * - Zero cookies and zero localStorage/sessionStorage persistent identifiers.
 * - Zero PII (no user IDs, no emails, no IP storage, no query strings beyond UTM tags).
 * - Respects Do Not Track (DNT) and Global Privacy Control (GPC).
 * - Skips local/file development origins so testing never pollutes production data.
 */
(function() {
    'use strict';

    var TELEMETRY_ENDPOINT = 'https://api.freerouting.app/v1/telemetry/track';
    var EVENT_NAME = 'Website Event';
    var MAX_LEN = 128;

    function isOptedOutOrLocal() {
        try {
            if (navigator.doNotTrack === '1' || window.doNotTrack === '1') {
                return true;
            }
            if (navigator.globalPrivacyControl === true) {
                return true;
            }
            var host = window.location.hostname || '';
            var proto = window.location.protocol || '';
            if (proto === 'file:' || host === 'localhost' || host === '127.0.0.1' || host === '') {
                return true;
            }
        } catch (e) {
            return true;
        }
        return false;
    }

    function clean(value) {
        if (value === null || value === undefined) {
            return '';
        }
        return String(value).trim().slice(0, MAX_LEN);
    }

    function getViewportBucket() {
        var w = window.innerWidth || 0;
        if (w < 640) {
            return 'mobile';
        }
        if (w < 1024) {
            return 'tablet';
        }
        return 'desktop';
    }

    function getReferrerHost() {
        try {
            if (!document.referrer) {
                return '';
            }
            var refUrl = new URL(document.referrer);
            if (refUrl.hostname === window.location.hostname) {
                return 'internal';
            }
            return clean(refUrl.hostname.toLowerCase());
        } catch (e) {
            return '';
        }
    }

    var ALLOWED_UTM_SOURCES = {
        app: true, cli: true, github: true, website: true, api: true, plugin: true
    };
    var ALLOWED_UTM_MEDIUMS = {
        routing_summary: true, user_settings: true, help_menu: true, banner: true,
        readme_notice: true, readme_footer: true, nav: true, hero: true,
        callout: true, footer: true, welcome_email: true, direct: true,
        plugin_footer: true, plugin_summary: true, plugin_banner: true
    };
    var ALLOWED_UTM_CAMPAIGNS = {
        donate: true, sponsorship: true, release: true
    };

    function allowlistedUtm(value, allowlist) {
        var normalized = clean(value).toLowerCase();
        return Object.prototype.hasOwnProperty.call(allowlist, normalized) ? normalized : '';
    }

    function getBaseProperties() {
        var params;
        try {
            params = new URLSearchParams(window.location.search);
        } catch (e) {
            params = null;
        }

        var browserLang = (navigator.languages && navigator.languages.length > 0)
            ? navigator.languages[0]
            : (navigator.language || '');

        return {
            page_path: clean(window.location.pathname || '/'),
            referrer_host: getReferrerHost(),
            utm_source: allowlistedUtm(params ? params.get('utm_source') : '', ALLOWED_UTM_SOURCES),
            utm_medium: allowlistedUtm(params ? params.get('utm_medium') : '', ALLOWED_UTM_MEDIUMS),
            utm_campaign: allowlistedUtm(params ? params.get('utm_campaign') : '', ALLOWED_UTM_CAMPAIGNS),
            browser_language: clean(browserLang.toLowerCase()),
            selected_language: clean((document.documentElement.lang || 'en').toLowerCase()),
            viewport_bucket: getViewportBucket()
        };
    }

    function track(eventAction, extraProps) {
        if (isOptedOutOrLocal() || !eventAction) {
            return;
        }

        var props = getBaseProperties();
        props.event_action = clean(eventAction);

        if (extraProps && typeof extraProps === 'object') {
            Object.keys(extraProps).forEach(function(key) {
                if (Object.prototype.hasOwnProperty.call(extraProps, key)) {
                    props[key] = clean(extraProps[key]);
                }
            });
        }

        var payload = {
            event: EVENT_NAME,
            context: {
                library: {
                    name: 'freerouting-website',
                    version: '1.0'
                }
            },
            properties: props
        };

        try {
            if (typeof fetch === 'function') {
                fetch(TELEMETRY_ENDPOINT, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify(payload),
                    keepalive: true,
                    mode: 'cors',
                    credentials: 'omit'
                }).catch(function() {
                    // Best-effort telemetry; never disrupt browsing.
                });
            }
        } catch (e) {
            // Best-effort telemetry; ignore errors.
        }
    }

    window.FRWebTelemetry = {
        track: track
    };

    document.addEventListener('DOMContentLoaded', function() {
        var path = (window.location.pathname || '/').toLowerCase();
        track('page_viewed');

        if (path.indexOf('thank-you') !== -1) {
            track('donation_completed');
        }

        // Automatically track named CTA links/buttons (excluding donate tier buttons handled by donate.html)
        document.querySelectorAll('a[id], button[id]').forEach(function(el) {
            if (el.hasAttribute('data-tier-id') || el.id === 'nav-toggle' || el.id === 'tab-monthly' || el.id === 'tab-onetime') {
                return;
            }
            if (el.id.indexOf('fr-cookie-') === 0) {
                return;
            }
            el.addEventListener('click', function() {
                track('cta_clicked', {
                    element_id: el.id
                });
            });
        });
    });
})();
