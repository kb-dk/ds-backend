-- Restriction groups on the Solr fields prod's ds-license uses, so the local filter query is valid against the Solr
-- schema. Every restriction group a user is not granted becomes a negative term in the filter query.
-- Runs after R__configure_licenses.sql (Flyway orders repeatable migrations by description), which is the unit-test
-- seed: it defines IndividueltForbud and Klausuleret on a "group" field that Solr does not have, so they are
-- repointed here. Unit tests do not load this devel folder.
-- The prod list of individually banned titles is not copied: the titles below are placeholders.

UPDATE grouptypes SET querystring = 'title:("Devel forbudt titel") OR title_strict:("Devel forbudt strikt titel")'
WHERE key_id = 'IndividueltForbud';

UPDATE grouptypes SET querystring = 'access_claused:true'
WHERE key_id = 'Klausuleret';

INSERT INTO grouptypes (id, key_id, value_dk, value_en, restriction, querystring, description_dk, description_en) VALUES
    (1790000000001, 'Bonanza', 'Bonanza', 'Bonanza', true,
     'access_comments:"Bonanza-indhold fra før oktober 1951"', 'Bonanza-indhold fra før oktober 1951', 'Bonanza content from before October 1951'),
    (1790000000002, 'Holdback', 'Holdback', 'Holdback', true,
     'holdback_expired_date:[NOW/DAY TO *]', 'Holdback ikke udløbet', 'Holdback not expired'),
    (1790000000003, 'Produktionskode', 'Produktionskode', 'Production code', true,
     'resource_description:"VideoObject" AND NOT production_code_allowed:true', 'TV med ikke-tilladt produktionskode', 'TV with a production code that is not allowed'),
    (1790000000004, 'DrIdRestricted', 'DR-id begrænset', 'DR id restricted', true,
     'dr_id_restricted:true', 'Begrænset på DR produktions-id', 'Restricted by DR production id'),
    (1790000000005, 'Sport', 'Sport', 'Sport', true,
     'holdback_name:"Sport" OR genre:Sport', 'Sport', 'Sport'),
    (1790000000006, 'DsIdRestricted', 'DS-id begrænset', 'DS id restricted', true,
     'ds_id_restricted:true', 'Begrænset på DS-id', 'Restricted by DS id'),
    (1790000000007, 'AccessMalfunction', 'Fejl i adgang', 'Access malfunction', true,
     'access_malfunction:true', 'Fejl i streaming', 'Streaming malfunction'),
    (1790000000008, 'IngenKaltura', 'Ingen Kaltura', 'No Kaltura', true,
     'has_kaltura_id:false OR kaltura_id:ERROR*', 'Ikke uploadet til Kaltura', 'Not uploaded to Kaltura')
ON CONFLICT DO NOTHING;
