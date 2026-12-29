-- Disposable, migrated Pulse database only. Never overwrite existing applications.
WITH apps AS (
    INSERT INTO pulse_apps(name, platform, package_name, app_key)
    SELECT 'ab25_' || i, 'android', 'com.example.ab' || i, 'pulse_ab25_' || i
    FROM generate_series(1, 3) i
    RETURNING id, app_key
)
INSERT INTO pulse_app_versions(app_id, version_name, build_number, download_url,
                               force_update, published, published_at)
SELECT id, '1.3', 3, 'https://example.invalid/test', app_key = 'pulse_ab25_1',
       1, (extract(epoch FROM now()) * 1000)::bigint FROM apps;
