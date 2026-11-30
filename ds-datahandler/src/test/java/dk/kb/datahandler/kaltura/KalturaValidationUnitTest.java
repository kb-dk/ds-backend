package dk.kb.datahandler.kaltura;

import com.kaltura.client.enums.EntryStatus;
import com.kaltura.client.types.APIException;
import dk.kb.kaltura.client.DsKalturaClient;
import dk.kb.storage.model.v1.DsRecordMinimalDto;
import dk.kb.storage.model.v1.StreamErrorTypeDto;
import dk.kb.storage.util.DsStorageClient;
import dk.kb.util.webservice.exception.InternalServiceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KalturaValidationUnitTest {
    static MockedStatic<KalturaValidationJob> service;
    private static final String ID = "record-456";
    private static final String FILE_ID = "file-123";
    private static final String KALTURA_ID = "0_test";

    @BeforeEach
    void initSetup() {
        // initKalturaClient now throws when the client can not be created, and a stub of it would call the real
        // method while stubbing (CALLS_REAL_METHODS). Setting the client makes initKalturaClient return early instead.
        KalturaValidationJob.kalturaClient = mock(DsKalturaClient.class);
        service = mockStatic(KalturaValidationJob.class, CALLS_REAL_METHODS);
    }

    @AfterEach
    void tearDown() {
        service.close();
        KalturaValidationJob.kalturaClient = null;
    }

    // ─── validateKalturaIds ────────────────────────────────────────────────────

    @Test
    void testValidateKalturaIds_whenStorageHasNoRecords_thenNoRecordIsCleared() {
        // Arrange
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(emptyRecords);

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        service.verify(() -> KalturaValidationJob.getEntryStatuses(any()), never());
        assertEquals(0, result);
    }

    @Test
    void testValidateKalturaIds_whenEntryIsReady_thenRecordIsNotCleared() {
        // Arrange

        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(List.of(KALTURA_ID)))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.READY));

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(0, result);
        service.verify(() -> KalturaValidationJob.getEntryStatus(any()), never());
        service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
    }

    @Test
    void testValidateKalturaIds_whenEntryHasNoContent_thenEntryIsDeletedAndKalturaIdIsCleared() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.NO_CONTENT));
        service.when(() -> KalturaValidationJob.deleteStream(any())).thenAnswer(inv -> null);
        service.when(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any())).thenAnswer(inv -> null);

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(1, result);
        service.verify(() -> KalturaValidationJob.deleteStream(eq(KALTURA_ID)), times(1));
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), eq(FILE_ID)), times(1));
    }

    @Test
    void testValidateKalturaIds_whenEntryErrorConverting_thenKalturaIdIsMarkedWithTranscodingError() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.ERROR_CONVERTING));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(1, result);
            verify(storageClient, times(1)).updateKalturaIdForRecord(FILE_ID, StreamErrorTypeDto.KALTURA_TRANSCODING.getValue());
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryErrorImporting_thenKalturaIdIsMarkedWithImportError() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.ERROR_IMPORTING));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(1, result);
            verify(storageClient, times(1)).updateKalturaIdForRecord(FILE_ID, StreamErrorTypeDto.KALTURA_IMPORT.getValue());
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryBlocked_thenKalturaIdIsMarkedWithBlockedError() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.BLOCKED));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(1, result);
            verify(storageClient, times(1)).updateKalturaIdForRecord(FILE_ID, StreamErrorTypeDto.KALTURA_BLOCKED.getValue());
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryScanFailure_thenKalturaIdIsMarkedWithScanError() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.SCAN_FAILURE));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(1, result);
            verify(storageClient, times(1)).updateKalturaIdForRecord(FILE_ID, StreamErrorTypeDto.KALTURA_SCAN.getValue());
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryInfected_thenKalturaIdIsMarkedWithScanError() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.INFECTED));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(1, result);
            verify(storageClient, times(1)).updateKalturaIdForRecord(FILE_ID, StreamErrorTypeDto.KALTURA_SCAN.getValue());
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryImporting_thenRecordIsSkipped() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.IMPORT));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(0, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryPreconvert_thenRecordIsSkipped() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.PRECONVERT));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(0, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryPending_thenRecordIsSkipped() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.PENDING));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(0, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryWaitingForModeration_thenRecordIsSkipped() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.MODERATE));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(0, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryHasUnhandledStatus_thenRecordIsSkipped() {
        // Arrange
        // DELETED is the only status without an action. Kaltura should not return it, as deleted entries are
        // filtered out, but any status the job does not handle must never cause a delete.
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.DELETED));

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(false);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(0, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenEntryDoesNotExistInKaltura_thenKalturaIdIsClearedWithoutDelete() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList())).thenReturn(Map.of());
        service.when(() -> KalturaValidationJob.getEntryStatus(KALTURA_ID)).thenReturn(null);
        service.when(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any())).thenAnswer(inv -> null);

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(1, result);
        service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), eq(FILE_ID)), times(1));
    }

    @Test
    void testValidateKalturaIds_whenMultipleDocuments_thenAccumulatesCount() {
        // Arrange
        DsRecordMinimalDto record1 = new DsRecordMinimalDto();
        record1.setId("id-1");
        record1.setReferenceId("file-1");
        record1.setKalturaId("kaltura-1");
        record1.setmTime(1_700_000_000L);
        DsRecordMinimalDto record2 = new DsRecordMinimalDto();
        record2.setId("id-2");
        record2.setReferenceId("file-2");
        record2.setKalturaId("kaltura-2");
        record2.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(
                record1,
                record2);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of("kaltura-1", EntryStatus.NO_CONTENT, "kaltura-2", EntryStatus.NO_CONTENT));
        service.when(() -> KalturaValidationJob.deleteStream(any())).thenAnswer(inv -> null);
        service.when(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any())).thenAnswer(inv -> null);

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(2, result);
        service.verify(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-1", "kaltura-2")), times(1));
        service.verify(() -> KalturaValidationJob.deleteStream(eq("kaltura-1")), times(1));
        service.verify(() -> KalturaValidationJob.deleteStream(eq("kaltura-2")), times(1));
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), eq("file-1")), times(1));
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), eq("file-2")), times(1));
    }

    @Test
    void testValidateKalturaIds_whenFetchStorageRecordsThrows_thenThrowsInternalServiceException() {
        // Arrange
        String expectedMessage = "Storage is down";
        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenThrow(new RuntimeException(expectedMessage));

        // Act and Assert
        Exception exception = assertThrows(InternalServiceException.class, () -> KalturaValidationJob.validateKalturaIds(false));
        assertEquals(expectedMessage, exception.getCause().getMessage());
    }

    @Test
    void testValidateKalturaIds_whenGetEntryStatusesThrows_thenThrowsInternalServiceException() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenThrow(new RuntimeException("Kaltura API error"));

        // Act and Assert
        assertThrows(InternalServiceException.class, () -> KalturaValidationJob.validateKalturaIds(false));
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
    }

    @Test
    void testValidateKalturaIds_whenGetEntryStatusesThrows_thenMessageNamesMTimeTheBatchWasFetchedFrom() {
        // Arrange
        DsRecordMinimalDto first = new DsRecordMinimalDto();
        first.setId("record-1");
        first.setReferenceId("file-1");
        first.setKalturaId("kaltura-1");
        first.setmTime(100L);
        DsRecordMinimalDto second = new DsRecordMinimalDto();
        second.setId("record-2");
        second.setReferenceId("file-2");
        second.setKalturaId("kaltura-2");
        second.setmTime(200L);

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.tv"), eq(0L), anyInt()))
                .thenReturn(List.of(first));
        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.tv"), eq(100L), anyInt()))
                .thenReturn(List.of(second));
        service.when(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-1")))
                .thenReturn(Map.of("kaltura-1", EntryStatus.READY));
        service.when(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-2")))
                .thenThrow(new RuntimeException("Kaltura API error"));

        // Act
        Exception exception = assertThrows(InternalServiceException.class, () -> KalturaValidationJob.validateKalturaIds(false));

        // Assert
        assertTrue(exception.getMessage().endsWith("batch after mTime=100"), exception.getMessage());
    }

    @Test
    void testValidateKalturaIds_whenKalturaIdIsMissingBlankOrErrorMarkerOrReferenceIdMissing_thenRecordIsSkipped() {
        // Arrange
        // Storage returns every record of the origin, so the job must filter out the ones it can not validate.
        DsRecordMinimalDto blank = new DsRecordMinimalDto();
        blank.setId("record-1");
        blank.setReferenceId("file-1");
        blank.setKalturaId("");
        blank.setmTime(1_700_000_000L);
        DsRecordMinimalDto valid = new DsRecordMinimalDto();
        valid.setId("record-2");
        valid.setReferenceId("file-2");
        valid.setKalturaId("kaltura-2");
        valid.setmTime(1_700_000_000L);
        DsRecordMinimalDto noKalturaId = new DsRecordMinimalDto();
        noKalturaId.setId("record-3");
        noKalturaId.setReferenceId("file-3");
        noKalturaId.setmTime(1_700_000_000L);
        DsRecordMinimalDto uploadError = new DsRecordMinimalDto();
        uploadError.setId("record-4");
        uploadError.setReferenceId("file-4");
        uploadError.setKalturaId("ERROR_FILE_MISSING");
        uploadError.setmTime(1_700_000_000L);
        DsRecordMinimalDto noReferenceId = new DsRecordMinimalDto();
        noReferenceId.setId("record-5");
        noReferenceId.setKalturaId("kaltura-5");
        noReferenceId.setmTime(1_700_000_000L);

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(blank, valid, noKalturaId, uploadError, noReferenceId), List.of());
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of("kaltura-2", EntryStatus.READY));

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(0, result);
        service.verify(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-2")), times(1));
        service.verify(() -> KalturaValidationJob.getEntryStatus(any()), never());
    }

    @Test
    void testValidateKalturaIds_whenEntryMissingFromBatchButReady_thenRecordIsNotCleared() {
        // Since Kaltura media.list can not be trusted to always return all ID's, each missing entry must be double
        // checked separately with media.get.

        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList())).thenReturn(Map.of());
        service.when(() -> KalturaValidationJob.getEntryStatus(KALTURA_ID)).thenReturn(EntryStatus.READY);

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(0, result);
        service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
    }

    @Test
    void testValidateKalturaIds_whenFallbackGetEntryStatusThrows_thenThrowsInternalServiceException() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList())).thenReturn(Map.of());
        service.when(() -> KalturaValidationJob.getEntryStatus(KALTURA_ID))
                .thenThrow(new RuntimeException("Kaltura API error"));

        // Act and Assert
        assertThrows(InternalServiceException.class, () -> KalturaValidationJob.validateKalturaIds(false));
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
    }

    @Test
    void testValidateKalturaIds_whenDryRun_thenNothingIsDeletedOrCleared() {
        // Arrange
        DsRecordMinimalDto notReady = new DsRecordMinimalDto();
        notReady.setId("record-1");
        notReady.setReferenceId("file-1");
        notReady.setKalturaId("kaltura-1");
        notReady.setmTime(1_700_000_000L);
        DsRecordMinimalDto notFound = new DsRecordMinimalDto();
        notFound.setId("record-2");
        notFound.setReferenceId("file-2");
        notFound.setKalturaId("kaltura-2");
        notFound.setmTime(1_700_000_000L);
        List<DsRecordMinimalDto> records = List.of(notReady, notFound);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of("kaltura-1", EntryStatus.ERROR_CONVERTING));
        service.when(() -> KalturaValidationJob.getEntryStatus("kaltura-2")).thenReturn(null);

        try (MockedConstruction<DsStorageClient> clients = mockConstruction(DsStorageClient.class)) {
            // Act
            int result = KalturaValidationJob.validateKalturaIds(true);
            DsStorageClient storageClient = clients.constructed().get(0);

            // Assert
            assertEquals(2, result);
            service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
            service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
            verify(storageClient, never()).updateKalturaIdForRecord(any(), any());
        }
    }

    @Test
    void testValidateKalturaIds_whenDryRunAndEntryReady_thenNothingWouldBeCleared() {
        // Arrange
        DsRecordMinimalDto record = new DsRecordMinimalDto();
        record.setId(ID);
        record.setReferenceId(FILE_ID);
        record.setKalturaId(KALTURA_ID);
        record.setmTime(1_700_000_000L);

        List<DsRecordMinimalDto> records = List.of(record);
        List<DsRecordMinimalDto> emptyRecords = List.of();

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(records, emptyRecords);
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of(KALTURA_ID, EntryStatus.READY));

        // Act
        int result = KalturaValidationJob.validateKalturaIds(true);

        // Assert
        assertEquals(0, result);
        service.verify(() -> KalturaValidationJob.deleteStream(any()), never());
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
    }

    @Test
    void testValidateKalturaIds_thenPagesEachOriginFromLastMTime() {
        // Arrange
        DsRecordMinimalDto first = new DsRecordMinimalDto();
        first.setId("record-1");
        first.setReferenceId("file-1");
        first.setKalturaId("kaltura-1");
        first.setmTime(100L);
        DsRecordMinimalDto second = new DsRecordMinimalDto();
        second.setId("record-2");
        second.setReferenceId("file-2");
        second.setKalturaId("kaltura-2");
        second.setmTime(200L);

        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.tv"), eq(0L), anyInt()))
                .thenReturn(List.of(first));
        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.tv"), eq(100L), anyInt()))
                .thenReturn(List.of(second));
        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.tv"), eq(200L), anyInt()))
                .thenReturn(List.of());
        service.when(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.radio"), eq(0L), anyInt()))
                .thenReturn(List.of());
        service.when(() -> KalturaValidationJob.getEntryStatuses(anyList()))
                .thenReturn(Map.of("kaltura-1", EntryStatus.READY, "kaltura-2", EntryStatus.READY));

        // Act
        int result = KalturaValidationJob.validateKalturaIds(false);

        // Assert
        assertEquals(0, result);
        service.verify(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-1")), times(1));
        service.verify(() -> KalturaValidationJob.getEntryStatuses(List.of("kaltura-2")), times(1));
        service.verify(() -> KalturaValidationJob.fetchStorageRecords(any(), eq("ds.radio"), eq(0L), anyInt()), times(1));
    }

    // ─── validateRecord ──────────────────────────────────────────────────────

    @Test
    void testValidateRecord_whenEntryMissingFromBatch_thenFallbackLookupIsCounted() {
        // Arrange
        ValidationSummary summary = new ValidationSummary();
        service.when(() -> KalturaValidationJob.getEntryStatus(KALTURA_ID)).thenReturn(EntryStatus.READY);

        // Act
        KalturaValidationJob.validateRecord(null, ID, FILE_ID, KALTURA_ID, null, false, summary);

        // Assert
        assertEquals(1, summary.getFallbackLookups());
        assertEquals(0, summary.size());
    }

    @Test
    void testValidateRecord_whenEntryFoundInBatch_thenNoFallbackLookup() {
        // Arrange
        ValidationSummary summary = new ValidationSummary();

        // Act
        KalturaValidationJob.validateRecord(null, ID, FILE_ID, KALTURA_ID, EntryStatus.READY, false, summary);

        // Assert
        assertEquals(0, summary.getFallbackLookups());
        service.verify(() -> KalturaValidationJob.getEntryStatus(any()), never());
    }

    @Test
    void testValidateRecord_whenEntryIsStillProcessing_thenSkippedIsCounted() {
        // Arrange
        ValidationSummary summary = new ValidationSummary();

        // Act
        KalturaValidationJob.validateRecord(null, ID, FILE_ID, KALTURA_ID, EntryStatus.PENDING, false, summary);

        // Assert
        assertEquals(1, summary.getSkipped());
        assertEquals(0, summary.size());
    }

    @Test
    void testValidateRecord_whenEntryHasUnhandledStatus_thenSkippedIsCounted() {
        // Arrange
        ValidationSummary summary = new ValidationSummary();

        // Act
        KalturaValidationJob.validateRecord(null, ID, FILE_ID, KALTURA_ID, EntryStatus.DELETED, false, summary);

        // Assert
        assertEquals(1, summary.getSkipped());
        assertEquals(0, summary.size());
    }

    @Test
    void testValidateRecord_whenNoContentDeleteFails_thenKalturaIdIsNotCleared() throws Exception {
        // Arrange
        // Clearing kaltura_id after a failed delete would leave the entry in Kaltura with no record pointing at it.
        ValidationSummary summary = new ValidationSummary();
        APIException permissionError = new APIException("No permission");
        permissionError.setCode("SERVICE_FORBIDDEN");
        doThrow(permissionError).when(KalturaValidationJob.kalturaClient).deleteEntry(KALTURA_ID);

        // Act
        InternalServiceException thrown = assertThrows(InternalServiceException.class, () ->
                KalturaValidationJob.validateRecord(null, ID, FILE_ID, KALTURA_ID, EntryStatus.NO_CONTENT, false, summary));

        // Assert
        assertSame(permissionError, thrown.getCause());
        service.verify(() -> KalturaValidationJob.clearKalturaIdForRecord(any(), any()), never());
        assertEquals(0, summary.size());
    }
}
