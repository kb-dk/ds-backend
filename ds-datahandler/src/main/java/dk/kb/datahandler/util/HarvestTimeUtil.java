package dk.kb.datahandler.util;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dk.kb.util.webservice.exception.InternalServiceException;
import dk.kb.util.webservice.exception.InvalidArgumentServiceException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.datahandler.model.v1.OaiTargetDto;
import dk.kb.datahandler.model.v1.OaiTargetDto.DateStampFormatEnum;

/**
 * All access to this class is syncronized since we are using filesystem as persistence.
 * HarvestTimeUtil methods are protected and called from unittest
 */
public class HarvestTimeUtil {
    public static final String DEFAULT_START_DATE = "1900-01-01T00:00:00Z"; //Used as start if no file has been written yet for that target
    private static final Logger log = LoggerFactory.getLogger(HarvestTimeUtil.class);
    private static final Charset UTF8 = StandardCharsets.UTF_8;
    private static final String DAY_PATTERN = "yyyy-MM-dd";

    public static synchronized String loadLastHarvestTime(OaiTargetDto oaiTarget) throws Exception {
        String oaiTargetNameFile = getFileNameFromOaiTarget(oaiTarget);        
        return loadLastHarvestTime(oaiTargetNameFile);        
    }

    public static synchronized void updateDatestampForOaiTarget(OaiTargetDto oaiTarget, String datestamp) {
        //Hack to fix datestamp returned from Preservica. Format returned are not in OAI standard and is parsed wrong (downgrade to seconds) when given to preservica.
        //Only preservica 6 does not, preservica 5 gives correct format.
        if (datestamp.length() > 20) { // 2021-03-24T19:57:34.123Z -> 2021-03-24T19:57:34Z
            datestamp=datestamp.substring(0,19) + "Z";
        }
        else if(datestamp.length() == 10) {
            datestamp = datestamp + "T00:00:00Z";
        }

        if (!validateOaiDateFormat(datestamp)) {
            log.error("Datestamp not valid format: " + datestamp + " for Oai target: " + oaiTarget.getName());
            throw new InvalidArgumentServiceException("Datastamp not valid format:" + datestamp);
        }

        String oaiTargetNameFile = getFileNameFromOaiTarget(oaiTarget);
        updateDatestampForOaiTarget(oaiTargetNameFile, datestamp);        
    }

    /**
     * Validate day format is of form at yyyy-MM-dd.
     * Example: 2024-02-09
     * 
     * @param day  Validate is of correct format
     */
    public static boolean validateDayFormat(String day) {
        SimpleDateFormat simpleDateFormat = new SimpleDateFormat(DAY_PATTERN,Locale.ROOT);
        simpleDateFormat.setLenient(false); //day must exist
        try {    	
            Date date = simpleDateFormat.parse(day);    	   
        }
        catch(Exception e) {
            log.warn("Parsing of day format failed:"+day);
            return false;
        }
        return true;
    }

    protected static String loadLastHarvestTime(String oaiTargetNameFile) throws Exception {
        Path oaiTargetFilePath = Paths.get( oaiTargetNameFile);
        if (!Files.exists(oaiTargetFilePath)) {            
            log.info("OAI target: " + oaiTargetNameFile + " does not have a last harvest time. Using default: " + DEFAULT_START_DATE);
            return DEFAULT_START_DATE;
        }
        else {                        
            String lastHarvestDate= getFirstLineFromFile(oaiTargetNameFile);
            if (!validateOaiDateFormat(lastHarvestDate)) {
                String errorMsg="Invalid saved last harvest dateformat: " + lastHarvestDate + " for file: " + oaiTargetNameFile;
                log.error(errorMsg);
                throw new InvalidArgumentServiceException(errorMsg);
            }

            log.info("OAI target: " + oaiTargetNameFile + " has last harvestDate: " + lastHarvestDate);
            return lastHarvestDate;
        }               
    }

    protected static void updateDatestampForOaiTarget(String oaiTargetNameFile, String datestamp) {
        try {
            deleteFileAndWriteToFile(oaiTargetNameFile, datestamp);
        } catch (IOException e) {
            log.warn("Datahandler was unable to update datestamp '{}' for OAI target in file: '{}'.",
                    datestamp, oaiTargetNameFile);
            throw new InternalServiceException(e);
        }
        log.info("Updated last harvest datestamp for oai target: '{}' with datestamp: '{}'", oaiTargetNameFile, datestamp);
    }

    protected static String getFileNameFromOaiTarget(OaiTargetDto oaiTarget) {
        return ServiceConfig.getOaiTimestampFolder() + "/" + oaiTarget.getName() + ".txt";
    }

    /**
     * How far an unfinished full search ingest has come.
     *
     * @param updated  the {@code xip.updated} everything up to has been ingested.
     * @param runStart when the run that a resume continues was first started. It bounds the OAI datestamp the run may
     *                 set when it completes.
     */
    public record FullIngestProgress(Instant updated, Instant runStart) {}

    /**
     * @return the progress of an unfinished full search ingest of the target, or null if no full search ingest is in
     *         progress.
     */
    public static synchronized FullIngestProgress loadFullIngestProgress(OaiTargetDto oaiTarget) {
        return loadFullIngestProgress(getFullIngestFileName(oaiTarget));
    }

    /**
     * Stores how far a full search ingest of the target has come, so a stopped run can be resumed from there.
     */
    public static synchronized void updateFullIngestProgress(OaiTargetDto oaiTarget, FullIngestProgress progress) {
        writeFullIngestProgress(getFullIngestFileName(oaiTarget), progress);
    }

    /**
     * Removes the progress of a full search ingest of the target, so the next full search ingest starts from the start.
     */
    public static synchronized void deleteFullIngestProgress(OaiTargetDto oaiTarget) {
        deleteFullIngestProgress(getFullIngestFileName(oaiTarget));
    }

    /**
     * Sets the OAI datestamp of the target after a completed full search ingest.
     * <p>
     * The search only returns objects that exist and match the search restrictions now. Deletions, and objects that
     * stopped matching, before the run are only delivered by the OAI delta import, so an existing datestamp is never
     * moved forward past them. The datestamp is also kept at least {@code margin} before the run start, so objects the
     * search index had not caught up with when the run started are fetched by the delta import.
     *
     * @return the datestamp the target now has.
     */
    public static synchronized String lowerDatestampAfterFullIngest(OaiTargetDto oaiTarget, Instant runStart,
                                                                     Duration margin) {
        return lowerDatestampAfterFullIngest(getFileNameFromOaiTarget(oaiTarget), runStart, margin);
    }

    protected static String lowerDatestampAfterFullIngest(String oaiTargetNameFile, Instant runStart,
                                                          Duration margin) {
        Instant datestamp = runStart.minus(margin).truncatedTo(ChronoUnit.SECONDS);
        if (Files.exists(Paths.get(oaiTargetNameFile))) {
            try {
                Instant existing = parseModifiedTimeFromToOffsetDatetime(loadLastHarvestTime(oaiTargetNameFile))
                        .toInstant();
                if (existing.isBefore(datestamp)) {
                    datestamp = existing;
                }
            } catch (Exception e) {
                throw new InternalServiceException("Could not read OAI datestamp from file: " + oaiTargetNameFile, e);
            }
        }
        String value = datestamp.toString();
        updateDatestampForOaiTarget(oaiTargetNameFile, value);
        return value;
    }

    // Line 1 is the xip.updated progress, line 2 the run start
    protected static FullIngestProgress loadFullIngestProgress(String fileName) {
        Path path = Paths.get(fileName);
        if (!Files.exists(path)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(path, UTF8);
            return new FullIngestProgress(Instant.parse(lines.get(0).trim()), Instant.parse(lines.get(1).trim()));
        } catch (IOException | DateTimeParseException | IndexOutOfBoundsException e) {
            throw new InternalServiceException("Could not read full ingest progress from file: " + fileName, e);
        }
    }

    // Written to a temporary file and moved in place, so a run killed while writing never leaves a partial timestamp
    protected static void writeFullIngestProgress(String fileName, FullIngestProgress progress) {
        Path tmp = Paths.get(fileName + ".tmp");
        try {
            Files.writeString(tmp, progress.updated() + "\n" + progress.runStart() + "\n", UTF8);
            Files.move(tmp, Paths.get(fileName), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new InternalServiceException("Could not write full ingest progress to file: " + fileName, e);
        }
    }

    protected static void deleteFullIngestProgress(String fileName) {
        try {
            Files.deleteIfExists(Paths.get(fileName));
        } catch (IOException e) {
            throw new InternalServiceException("Could not delete full ingest progress file: " + fileName, e);
        }
    }

    protected static String getFullIngestFileName(OaiTargetDto oaiTarget) {
        return ServiceConfig.getOaiTimestampFolder() + "/" + oaiTarget.getName() + ".fullingest.txt";
    }

    protected static String getFirstLineFromFile(String fileName) throws IOException {
        BufferedReader br = new BufferedReader(new FileReader(fileName, UTF8)); 
        String line = br.readLine(); 
        br.close();
        return line;
    }

    protected static void deleteFileAndWriteToFile(String fileName, String lastHarvestDate) throws IOException {        
        Files.deleteIfExists(Paths.get(fileName));                
        FileOutputStream outputStream = new FileOutputStream(fileName);
        byte[] strToBytes = lastHarvestDate.getBytes(UTF8);
        outputStream.write(strToBytes);
        outputStream.close();                        
    }

    /**
     * Validate UTC timestamp, format is strict and only seconds allowed
     * example: 2021-03-24T19:57:34Z
     */
    public static boolean validateOaiDateFormat(String datestamp) {
        try {
            DateTimeFormatter.ISO_DATE_TIME.parse(datestamp);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /**
     * Some OAI servers only support day yyyy-MM-dd format and UTC format will be reduced to day 
     * 
     * @param date in UTC format
     * @param oaiTarget The oai target that has the datestamp format
     * @return date in UTC format or date in day format
     */
    private static String formatDateForOaiTarget(String date, OaiTargetDto oaiTarget) {
        if (oaiTarget.getDateStampFormat().equals(DateStampFormatEnum.DATETIME)) {
            if(date.length() == 10) {
                date = date + "T00:00:00Z"; // expand if not already date
            }
            return date;
        }
        else {
            return date.substring(0,10); //reduce
        }                
    }

    /**
     * Some OAI targets needs to be split into days instead of a full date interval. 
     * Will format from and until date to a format supported by the OAI target
     * 
     * @param oaiTarget The OAI target to generate intervals for. The interval timeformat will match what the oai target has defined. 
     * @param from  Generate day intervals starting from this day (included). If null it will start from the start_day attribute defined for the oai target.
     * 
     */
    public static String generateFrom(OaiTargetDto oaiTarget, String from){
        if(from != null) {
            if (!HarvestTimeUtil.validateOaiDateFormat(from)) {
                log.warn("From datestamp not in UTC format:" + from); //Should not happen as this is called internally only
                throw new InvalidArgumentServiceException("From datestamp not in UTC format:" + from);
            }
        }        
        else { //From is null and set default        
            //From date          
           from = HarvestTimeUtil.DEFAULT_START_DATE; //year 1900.
                  
        }

        String fromFormatted = formatDateForOaiTarget(from, oaiTarget);                         
        return fromFormatted;
    }

    /**
     * Parsing modifiedTimeFrom to an OffsetDateTime so it can be saved in the Job table.
     * If parsing fails we try adding `T00:00:00Z` to the date
     *
     * @param modifiedTimeFrom
     * @return modifiedTimeFrom parsed to an Instant
     */
    public static OffsetDateTime parseModifiedTimeFromToOffsetDatetime(String modifiedTimeFrom) {
        String modifiedTimeFromWithHours;
        OffsetDateTime offsetDateTimeModifiedTimeFrom;

        try {
            offsetDateTimeModifiedTimeFrom = OffsetDateTime.ofInstant(Instant.parse(modifiedTimeFrom), ZoneOffset.UTC);
        } catch (DateTimeParseException dateTimeParseException) {
            if(modifiedTimeFrom.length() == 10) {
                log.info("modifiedTimeFrom was probably only a date: {}, so adding hours to a new String modifiedTimeFromWithHours", modifiedTimeFrom);

                modifiedTimeFromWithHours = modifiedTimeFrom + "T00:00:00Z";// expand modifiedTimeFrom if it's only a date

                offsetDateTimeModifiedTimeFrom = OffsetDateTime.ofInstant(Instant.parse(modifiedTimeFromWithHours), ZoneOffset.UTC);
            } else {
                log.error("Failed to parse: {}, DateTimeParseException was cast: {}", modifiedTimeFrom, dateTimeParseException.getMessage(), dateTimeParseException);

                throw new InvalidArgumentServiceException("Invalid from query parameter: ", dateTimeParseException.getMessage());
            }
        }
        return offsetDateTimeModifiedTimeFrom;
    }
}
