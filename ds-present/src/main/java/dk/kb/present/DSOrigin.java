/*
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */
package dk.kb.present;

import dk.kb.present.config.OriginConfig;
import dk.kb.present.model.v1.FormatDto;
import dk.kb.present.storage.Storage;
import dk.kb.storage.model.v1.DsRecordDto;

import dk.kb.storage.model.v1.RecordTypeDto;
import dk.kb.storage.model.v1.TranscriptionDto;
import dk.kb.util.Timing;
import dk.kb.util.webservice.exception.InvalidArgumentServiceException;
import dk.kb.util.webservice.exception.ServiceException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * An origin encapsulates access to a logical collection ("samling"). It uses the same origins as ds-storage and
 * is typically backed by a ds-storage instance.
 * Access is read-only and always with an explicit export format. The format can be {@code raw} for direct proxying to
 * the connected ds-storage, but common use case is to request MODS, JSON-LD (schema.org) or SolrJSON representations.
 */
public class DSOrigin {
    // Origin-specific properties
    private static final Logger log = LoggerFactory.getLogger(DSOrigin.class);
    private static final Logger transformationErrorsLog = LoggerFactory.getLogger("dk.kb.transformation.errors");

    /**
     * The ID of the origin, primarily used for debugging and configuration.
     */
    private final String id;

    /**
     * recordIDs always starts with the origin followed by underscore, e.g. {@code images-dsfl_internalid1234}.
     * The prefix must be present for all recordIDs used for lookup.
     * This might be the same as the {@link #id} but it is not a requirement.
     */
    private final String prefix;

    /**
     * Human-readable description of the origin.
     */
    private final String description;

    /**
     * Encapsulation of the backing storage for the origin. This will typically be a ds-storage service.
     */
    private final Storage storage;

    /**
     * Optional origin, with fallback to the default origin for {@link Storage}.
     */
    private final String origin;

    /**
     * Map from format -> view. A view is at the core an array of transformations and responsible for transforming
     * metadata to the requested format.
     */
    private final Map<String, View> views; // keys are lowercase

    /**
     * Type of metadata records to obtain from the service. Metadata can be structured in different files and often
     * the needed metadata is delivered in a specific type. This variable defines which type of metadata records that
     * are to be delivered.
     * These types are currently:
     * {@link RecordTypeDto#COLLECTION}
     * {@link RecordTypeDto#DELIVERABLEUNIT}
     * {@link RecordTypeDto#MANIFESTATION}
     */
    private final RecordTypeDto recordRequestType;

    /**
     * Create an origin based on the given conf. The storageHandler is expected to be initialized and should contain
     * the storage specified for the origin.
     *
     * @param conf configuration for the origin.
     * @param storageHandler previously initialized pool of storages.
     */
    public DSOrigin(OriginConfig conf, StorageHandler storageHandler) {
        id = conf.getId();
        origin = conf.getOrigin();
        prefix = conf.getPrefix();
        description = conf.getDescription();
        recordRequestType = RecordTypeDto.valueOf(conf.getRecordRequestType());
        storage = storageHandler.getStorage(conf.getStorage()); // null means default storage

        views = conf.getViews().stream()
                .map(viewConf -> new View(viewConf, origin))
                .collect(Collectors.toMap(view -> view.getId().toLowerCase(Locale.ROOT), view -> view));

        log.info("Created " + this);
    }

    /**
     * Retrieve the record with the given id and transform it to the given format before delivery.
     * A failing SolrJSON transformation is also written to the transformation errors log.
     *
     * @param recordID an ID for a record.
     * @param format the format of the record. See {@link #getViews()} for available formats.
     * @return the record with the given id in the given format.
     * @throws ServiceException if the record could not be retrieved or transformed.
     */
    public String getRecord(String recordID, FormatDto format) throws ServiceException {
        Timing timing = Stats.getViewTimer(id, format.getValue().toLowerCase(Locale.ROOT));

        // Timing is both overall and with sub-timings for retrieval and transformation
        return timing.measure(() -> {
            DsRecordDto record = timing.getChild("retrieve").measure(() ->
                    storage.getDSRecord(recordID));
            return timing.getChild("transform").measure(() -> {
                View view = getView(format);
                try {
                    return view.apply(record);
                } catch (RuntimeException e) {
                    if (format == FormatDto.SOLRJSON) {
                        logTransformationError(record, format, e);
                    }
                    throw e;
                }
            });
        });
    }

    /**
     * Retrieve a record with the given ID in ds-storage record format.
     * Storages that are not {@link dk.kb.present.storage.DSStorage} will deliver best-effort {@link DsRecordDto}s,
     * but full representation is not guaranteed.
     *
     * @param recordID an ID for a record.
     * @return the record in ds-storage record format.
     * @throws ServiceException if the record could not be retrieved.
     */
    public TranscriptionDto getTranscriptionByFileId(String fileId) throws ServiceException {
        return storage.getTranscriptionByFileId(fileId);
    }

    /**
     * Retrieve a record with the given ID in ds-storage record format.
     * Storages that are not {@link dk.kb.present.storage.DSStorage} will deliver best-effort {@link DsRecordDto}s,
     * but full representation is not guaranteed.
     * @param recordID an ID for a record.
     *
     * @return the record in ds-storage record format.
     * @throws ServiceException if the record could not be retrieved.
     */
    public DsRecordDto getDSRecord(String recordID) throws ServiceException {
        return storage.getDSRecord(recordID);
    }

    /**
     * Write a failed transformation to the transformation errors log.
     *
     * @param record the record that could not be transformed.
     * @param format the format it was transformed to.
     * @param e      the failure.
     */
    private static void logTransformationError(DsRecordDto record, FormatDto format, Exception e) {
        transformationErrorsLog.error("An error occurred when transforming record with ID: '{}' to format '{}'. Error is caused by: '{}'.", record.getId(), format,
                e.toString());
    }

    /**
     * @return the ID of the origin, primarily used for debugging and configuration.
     */
    public String getId() {
        return id;
    }

    /**
     * recordIDs always starts with the origin followed by underscore, e.g. {@code images-dsfl_internalid1234}.
     * The prefix must be present for all recordIDs used for lookup.
     * This might be the same as the {@link #id} but it is not a requirement.
     *
     * @return the prefix for recordIDs in the origin.
     */
    public String getPrefix() {
        return prefix;
    }

    /**
     * @return human-readable description of the origin.
     */
    public String getDescription() {
        return description;
    }

    /**
     * Map from format -> view. A view is at the core an array of transformations and responsible for transforming
     * metadata to the requested format.
     *
     * @return the available views (aka formats) for this origin. Keys are lowercase.
     */
    public Map<String, View> getViews() {
        return views;
    }

    /**
     * Locate the View which matches the given format (View ID == format.toLowerCase()).
     *
     * @param format the ID of the View.
     * @return a View matching the given format aka ID.
     * @throws InvalidArgumentServiceException if no View could be located.
     */
    public View getView(FormatDto format) {
        View view = views.get(format.getValue().toLowerCase(Locale.ROOT));
        if (view == null) {
            throw new InvalidArgumentServiceException(
                    "The format '" + format + "' is not supported for origin '" + id + "'");
        }
        return view;
    }

    /**
     * @param view any given view, e.g. {@code DOMS} or {@code raw}.
     * @return true if the origin supports the view.
     */
    public boolean supportsView(String view) {
        return views.containsKey(view.toLowerCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return "DSOrigin(" +
               "id='" + id + '\'' +
               ", prefix='" + prefix + '\'' +
               ", description='" + description + '\'' +
               ", storage=" + storage +
               ", origin=" + origin +
               ", recordtype= " + recordRequestType +
               ", views=" + views +
               ')';
    }
}
