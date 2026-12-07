-- Published, signed pilot artifact. Preserve all earlier records and never force an upgrade.
DO $$
BEGIN
    IF (SELECT COUNT(*) FROM app_releases WHERE UPPER(platform) = 'ANDROID' AND version_code = 20) > 1 THEN
        RAISE EXCEPTION 'Android release 20 has ambiguous platform variants; reconcile before migrating';
    END IF;
    IF EXISTS (
        SELECT 1 FROM app_releases WHERE UPPER(platform) = 'ANDROID' AND version_code = 20
        AND (version_name <> '1.1.18' OR UPPER(channel) <> 'PRODUCTION'
            OR download_url <> 'https://github.com/gymvip-upeu/gymvip-mobile/releases/download/v1.1.18-build20/GYM_VIP_1.1.18_build20.apk'
            OR LOWER(sha256_checksum) <> 'a28a051feeb205dce577b3fc76ee8661546220a80cf8692cdcda006fbbe671eb'
            OR file_size_bytes <> 36831893 OR min_supported_version_code <> 1 OR is_mandatory)
    ) THEN
        RAISE EXCEPTION 'Android release 20 conflicts with the verified published artifact; reconcile before migrating';
    END IF;
    INSERT INTO app_releases (id, platform, version_code, version_name, channel,
        download_url, sha256_checksum, file_size_bytes, release_notes,
        min_supported_version_code, is_mandatory, is_active)
    SELECT 'f1000000-0000-4000-8000-000000000020'::UUID, 'ANDROID', 20, '1.1.18', 'PRODUCTION',
        'https://github.com/gymvip-upeu/gymvip-mobile/releases/download/v1.1.18-build20/GYM_VIP_1.1.18_build20.apk',
        'a28a051feeb205dce577b3fc76ee8661546220a80cf8692cdcda006fbbe671eb', 36831893,
        'Piloto Azure: afiliación y sede, caché por cuenta/API y aislamiento de cola offline. Actualiza sin desinstalar para conservar tus registros locales.',
        1, FALSE, TRUE
    WHERE NOT EXISTS (SELECT 1 FROM app_releases WHERE UPPER(platform) = 'ANDROID' AND version_code = 20)
    ON CONFLICT (platform, version_code) DO NOTHING;
END $$;
