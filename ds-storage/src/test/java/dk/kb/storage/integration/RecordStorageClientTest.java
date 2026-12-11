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
package dk.kb.storage.integration;

import dk.kb.storage.config.ServiceConfig;
import dk.kb.storage.model.v1.DsRecordDto;
import dk.kb.storage.model.v1.OriginCountDto;
import dk.kb.storage.model.v1.OriginDto;
import dk.kb.storage.model.v1.RecordsCountDto;
import dk.kb.storage.model.v1.TranscriptionDto;
import dk.kb.storage.util.DsStorageClient;
import dk.kb.util.oauth2.KeycloakUtil;
import dk.kb.util.webservice.OAuthConstants;
import dk.kb.util.yaml.YAML;
import org.apache.cxf.jaxrs.utils.JAXRSUtils;
import org.apache.cxf.message.MessageImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

/**
 * Integration test on class level, will not be run by automatic build flow.
 * Call 'kb init' to fetch YAML property file with server urls
 */
@Tag("integration")
public class RecordStorageClientTest {
    private static final Logger log =  LoggerFactory.getLogger(RecordStorageClientTest.class);

    private static DsStorageClient remote = null;
    private static String dsStorageDevel=null;

    @BeforeAll
    static void setUp() throws Exception{
        // ServiceConfig now loads a single YAML file, so the integration-only overlay (server-internal, not
        // in git - see the file itself) is no longer merged in through ServiceConfig. It only carries
        // 'integration.*' keys used solely by this test, so it is read directly with kb-util's YAML instead.
        YAML integrationConf;
        try {
            ServiceConfig.initialize("conf/ds-storage-behaviour.yaml");
            integrationConf = YAML.resolveLayeredConfigs("ds-storage-integration-test.yaml");
            dsStorageDevel = integrationConf.getString("integration.devel.storage");
            remote = new DsStorageClient(dsStorageDevel);
        } catch (IOException e) {
            e.printStackTrace();
            log.error("Integration yaml 'ds-storage-integration-test.yaml' file most be present. Call 'kb init'");
            fail();
            return;
        }

        try {
            String keyCloakRealmUrl= integrationConf.getString("integration.devel.keycloak.realmUrl");
            String clientId=integrationConf.getString("integration.devel.keycloak.clientId");
            String clientSecret=integrationConf.getString("integration.devel.keycloak.clientSecret");
            String token=KeycloakUtil.getKeycloakAccessToken(keyCloakRealmUrl, clientId, clientSecret);
            log.info("Retrieved keycloak access token:"+token);

            //Mock that we have a JaxRS session with an Oauth token as seen from within a service call.
            MessageImpl message = new MessageImpl();
            message.put(OAuthConstants.ACCESS_TOKEN_STRING,token);
            MockedStatic<JAXRSUtils> mocked = mockStatic(JAXRSUtils.class);
            mocked.when(JAXRSUtils::getCurrentMessage).thenReturn(message);

        }
        catch(Exception e) {
            log.warn("Could not retrieve keycloak access token. Service will be called without Bearer access token");
            e.printStackTrace();
        }
    }

    @Test
    public void testGetOriginConfiguration() {
         List<OriginDto> originConfiguration = remote.getOriginConfiguration();
         OriginDto originDto = originConfiguration.get(0);
         assertTrue(originConfiguration.size() > 0);
         assertNotNull(originDto.getName());

    }

    public void testGetOriginStatistics()  {
         List<OriginCountDto> originStatistics = remote.getOriginStatistics();
         OriginCountDto dto = originStatistics.get(0);
         assertTrue(originStatistics.size() > 0);
         assertTrue(dto.getCount() >=0);
    }

    @Test
    public void testGetRecord() {
        String id = "kb.image.luftfo.luftfoto:oai:kb.dk:images:luftfo:2011:maj:luftfoto:object187744";
      try {
        DsRecordDto record = remote.getRecord(id,false);
        log.info("Loaded record from storage with id: '{}'", record.getId());
      }
      catch(Exception e) {
         //ignore.
          log.debug("Record not found in integration test.");
      }
    }

    @Test
    public void testTouchRecord() {
        String id = "ds.tv:oai:io:a89956ea-4e17-4756-92da-c196b59dbcc5";
        RecordsCountDto recordsCountDto = remote.touchRecord(id);

        assertEquals(1, recordsCountDto.getCount());
    }

    @Test
    public void testMarkRecordForDelete() {
         String id="ds.radio:oai:io:8f8f2da9-98e3-4ba2-aa6c-XXXXXX";  //does not exist
         RecordsCountDto  marked = remote.markRecordForDelete(id);
         assertEquals(0,marked.getCount());

    }

    @Test
    public void testUpdateReferenceId() {
         String recordId="ds.radio:oai:io:8f8f2da9-98e3-4ba2-aa6c-XXXXX";
         String refId="1234";
         remote.updateReferenceIdForRecord(recordId, refId);
    }

    @Test
    public void testUpdateKalturaIdForRecord() {
         String refId="1234";
         String kalturaId="1234";
         remote.updateKalturaIdForRecord(refId,kalturaId);
    }

    @Test
    public void testGetTranscription() throws IOException {
        String fileId="7abbf6ff-3fda-41db-9632-b48343bb88bd";        
        TranscriptionDto transcription = remote.getTranscriptionByFileId(fileId);
        String snippet="kvindekvoter";
        assertTrue(transcription.getTranscription().indexOf(snippet)>0);
    }
}
