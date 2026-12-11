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

import dk.kb.present.config.ServiceConfig;
import dk.kb.present.model.v1.FormatDto;
import dk.kb.present.model.v1.OriginDto;
import dk.kb.present.model.v1.ViewDto;
import dk.kb.present.util.SolrDocumentationExtractor;

import dk.kb.util.webservice.exception.NotFoundServiceException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/**
 *
 */
public class PresentFacade {
    private static final Logger log = LoggerFactory.getLogger(PresentFacade.class);

    private static OriginHandler originHandler;

    /**
     * Optional warmUp (initialization) for fail early.
     */
    public static void warmUp() {
        getOriginHandler();
    }

    private static OriginHandler getOriginHandler() {
        if (originHandler == null) {
            originHandler = new OriginHandler(ServiceConfig.getOrigins(), ServiceConfig.getOriginPrefixPattern(),
                    ServiceConfig.getRecordIdPattern(), ServiceConfig.getStorages());
        }
        return originHandler;
    }

    // TODO: What about setting the MIME type?

    /**
     * Derived an origin from the recordID and requests the record from that, with the specified format.
     *
     * @param recordID an ID for a record in any known origin.
     * @param format the wanted format (origin specific).
     * @return the record in the given format.
     * @throws NotFoundServiceException if the record or the format was unknown.
     */
    public static String getRecord(String recordID, FormatDto format) {
        return getOriginHandler().getRecord(recordID, format);
    }

    /**
     * @param id ID for an origin.
     * @return the origin with the given ID.
     * @throws NotFoundServiceException if the origin was not known.
     */
    public static OriginDto getOrigin(String id) {
        DSOrigin origin = getOriginHandler().getOrigin(id);
        if (origin == null) {
            throw new NotFoundServiceException("A origin with the id '" + id + "' could not be located. " +
                                               "Supported origins are " + originHandler.getOriginIDs());
        }
        return toDto(origin);
    }

    /**
     * @return all known origins.
     */
    public static List<OriginDto> getOrigins() {
        return getOriginHandler().getOrigins().stream()
                .map(PresentFacade::toDto)
                .collect(Collectors.toList());
    }

    // TODO: storage is not returned as that is internal information. With elevated privileges this might be added?
    private static OriginDto toDto(DSOrigin origin) {
        return new OriginDto()
                .id(origin.getId())
                .prefix(origin.getPrefix())
                .description(origin.getDescription())
                .views(origin.getViews().values().stream()
                               .map(PresentFacade::toDto)
                               .collect(Collectors.toList()));
    }

    private static ViewDto toDto(View view) {
        return new ViewDto()
                .id(view.getId())
                .mime(view.getMime().toString());
    }

    /**
     * Converts a raw solr schema to a human-readable version.
     *
     * @param rawSchema the schema to convert.
     * @param format the format which it gets converted to.
     * @return the transformed solr schema in the specified format.
     */
    public static String transformSolrSchema(String rawSchema, String format) throws IOException {
        return SolrDocumentationExtractor.transformSchema(rawSchema, format);
    }
}
