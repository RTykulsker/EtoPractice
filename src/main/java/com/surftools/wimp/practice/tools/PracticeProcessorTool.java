/**

The MIT License (MIT)

Copyright (c) 2025, Robert Tykulsker

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.


*/

package com.surftools.wimp.practice.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.stream.Stream;

import org.kohsuke.args4j.CmdLineParser;
import org.kohsuke.args4j.Option;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.surftools.utils.BuildInfo;
import com.surftools.utils.FileUtils;
import com.surftools.wimp.configuration.Key;
import com.surftools.wimp.core.MessageManager;
import com.surftools.wimp.generator.PracticeJsonMessageDeserializer;
import com.surftools.wimp.processors.std.PipelineProcessor;
import com.surftools.wimp.schedule.ScheduleCheckResult;
import com.surftools.wimp.schedule.ScheduleManager;
import com.surftools.wimp.schedule.ScheduleRecord;
import com.surftools.wimp.utils.config.IConfigurationManager;
import com.surftools.wimp.utils.config.impl.PropertyFileConfigurationManager;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.core.FileAppender;

public class PracticeProcessorTool {
	public static final String REFERENCE_MESSAGE_KEY = "referenceMessage";
	public static final String COOKED_INSTRUCTIONS_KEY = "cookedInstructions";
	public static final String RAW_INSTRUCTIONS_KEY = "rawInstructions";
	public static final String CONFIGURATION_FILE_KEY = "configurationFileName";
	public static final String NEXT_EXERCISE_DATE_STRING = "nextExerciseDateString";

	static {
		System.setProperty("logback.configurationFile", "resources/logback.xml");
	}

	private static final Logger logger = LoggerFactory.getLogger(PracticeProcessorTool.class);
	private PropertyFileConfigurationManager cm;

	@Option(name = "--exerciseDate", usage = "date of practice exercise in yyyy-MM-dd format", required = true)
	private String exerciseDateString = null;

	@Option(name = "--enableFinalize", usage = "to rename output,  email to ETO folks upon completion", required = false)
	private boolean enableFinalize = false;

	@Option(name = "--config", usage = "practice onfiguration file name", required = true)
	private String configurationFileName;

	private ScheduleCheckResult checkResult;
	private ScheduleRecord scheduleRecord;

	public static final String DASHES_72 = "---------------------------------------------------------------------";

	public static void main(String[] args) {
		var tool = new PracticeProcessorTool();
		CmdLineParser parser = new CmdLineParser(tool);
		try {
			parser.parseArgument(args);
			tool.run();
		} catch (Exception e) {
			e.printStackTrace(System.err);
			parser.printUsage(System.err);
		}
	}

	public void run() {
		try {
			logger.info("begin run");
			logger.info("Build version: " + BuildInfo.VERSION + ", Build date: " + BuildInfo.BUILD_TIME);

			cm = new PropertyFileConfigurationManager(configurationFileName, Key.values());
			var mm = new MessageManager();
			var originalExerciseDateString = exerciseDateString;
			exerciseDateString = parse(exerciseDateString, cm);
			addDatedLogger(cm);

			var exerciseDate = LocalDate.parse(exerciseDateString);

			var messageType = scheduleRecord.messageType();
			var dayOfWeek = scheduleRecord.date().getDayOfWeek().toString();
			logger.info("Exercise Date: " + exerciseDate.toString() + ", " + dayOfWeek + ",  exercise message type: "
					+ messageType.toString());

			var exercisesPathName = cm.getAsString(Key.PATH_EXERCISES);
			logger.info("exercises home: " + exercisesPathName);

			// make exercises folder if needed
			var exerciseYearString = String.valueOf(exerciseDate.getYear());
			FileUtils.createDirectory(Path.of(exercisesPathName, exerciseYearString, exerciseDateString));
			FileUtils.createDirectory(Path.of(exercisesPathName, exerciseYearString, exerciseDateString, "input"));

			// fail fast on reading reference.json, instructions.txt
			var instructionsPathName = cm.getAsString(Key.PATH_INSTRUCTIONS);
			logger.info("instructions home: " + instructionsPathName);
			var instructionsDirPath = Path.of(instructionsPathName, exerciseYearString, exerciseDateString,
					exerciseDateString);
			logger.info("instructions dir: " + instructionsDirPath.toString());
			checkSourceOfTruthThisExercise(instructionsDirPath);

			var instructionsPath = Path.of(instructionsDirPath.toString() + "-reference.json");
			var jsonString = copyReferenceFilesToInputIfNeededAndRead(instructionsPath, exerciseYearString, cm);
			var deserializer = new PracticeJsonMessageDeserializer();
			var referenceMessage = deserializer.deserialize(jsonString, messageType);

			var winlinkCallsign = cm.getAsString(Key.WINLINK_NOTIFICATION_SOURCE);
			logger.info("Winlink callsign: " + winlinkCallsign);

			final var dtf = DateTimeFormatter.ofPattern("yyyy-MM-dd");

			var instructionText = "";
			var nextSchedule = checkResult.nextOutput();
			if (nextSchedule != null) {
				var nextExerciseDate = nextSchedule.date();
				if (nextExerciseDate == null) {
					instructionText = "No instructions for next exercise are currently available";
				} else {
					var sb = new StringBuilder();
					if (!nextSchedule.isPractice()) {
						sb.append("\n\n" + DASHES_72 + "\n\n");
						var text = """
								INSTRUCTIONS for next week:
								Next Thursday is a \"Third Thursday Training Exercise\".
								These instructions are simply too large for a Winlink messages,
								so look for instructions on our web site at https://emcomm-training.org/Winlink_Thursdays.html
								            """;
						sb.append(text);
					} else {
						// we *probably* don't want this week,
						if (originalExerciseDateString.equals("next")) {
							nextSchedule = checkResult.nextNextOutput();
							nextExerciseDate = checkResult.nextNextOutput().date();
						}
						var nextExerciseYear = nextExerciseDate.getYear();
						var nextExerciseDateString = dtf.format(nextExerciseDate);
						var instructionPath = Path.of(instructionsPathName, String.valueOf(nextExerciseYear),
								nextExerciseDateString, nextExerciseDateString + "-instructions.txt");
						instructionText = Files.readString(instructionPath);
						mm.putContextObject(RAW_INSTRUCTIONS_KEY, instructionText);
						mm.putContextObject(NEXT_EXERCISE_DATE_STRING, nextExerciseDateString);
						checkSourceOfTruthNextExercise(nextExerciseDateString, instructionText);
						sb.append("\n\n" + DASHES_72 + "\n\n");
						sb.append("INSTRUCTIONS for " + nextExerciseDateString + "\n\n");
						sb.append(instructionText);
						sb.append("\n\n");
					}
					instructionText = sb.toString();
				} // end if normal practice
			} // end if nextSchedule != null

			// create the rest of our configuration on the fly
			cm.putString(Key.EXERCISE_DATE, exerciseDateString);
			cm.putString(Key.EXERCISE_NAME, "ETO Weekly Practice for " + exerciseDateString);

			cm.putString(Key.EXPECTED_MESSAGE_TYPES, messageType.toString());

			var windowOpenDate = exerciseDate.minusDays(5);
			cm.putString(Key.EXERCISE_WINDOW_OPEN, dtf.format(windowOpenDate) + " 00:00");
			var windowCloseDate = exerciseDate.plusDays(1);
			cm.putString(Key.EXERCISE_WINDOW_CLOSE, dtf.format(windowCloseDate) + " 08:00");

			cm.putString(Key.PIPELINE_STDIN, "Read,Classifier,Filter,Acknowledgement,Deduplication");
			cm.putString(Key.PIPELINE_MAIN, messageType.getPracticeProcessorName());
			cm.putString(Key.PIPELINE_STDOUT, "Write,HistoryMap,ExerciseSummary,ParticipantHistory,Cleanup,Finalize");

			var edPrefix = "com.surftools.wimp.practice.misc.Practice";
			cm.putString(Key.ALL_FEEDBACK_TEXT_EDITOR, edPrefix + "AllFeedbackTextEditor");
			cm.putString(Key.BODY_TEXT_EDITOR, edPrefix + "BodyTextEditor");

			cm.putString(Key.OUTBOUND_MESSAGE_SOURCE, winlinkCallsign);
			cm.putString(Key.OUTBOUND_MESSAGE_SENDER, "ETO-PRACTICE");
			cm.putString(Key.OUTBOUND_MESSAGE_SUBJECT, "ETO Practice Exercise Feedback");

			cm.putBoolean(Key.ENABLE_FINALIZE, enableFinalize);

			mm.putContextObject(REFERENCE_MESSAGE_KEY, referenceMessage);
			mm.putContextObject(COOKED_INSTRUCTIONS_KEY, instructionText);
			mm.putContextObject(CONFIGURATION_FILE_KEY, configurationFileName);

			var pipeline = new PipelineProcessor();
			pipeline.initialize(cm, mm);
			pipeline.process();
			pipeline.postProcess();

		} catch (Exception e) {
			logger.error("Exception: " + e.getLocalizedMessage());
			e.printStackTrace();
		}
		logger.info("end run");
	}

	/**
	 * copy all files in the referencePath (for the given exerciseDate) to input
	 *
	 * this allows for a durable copy (after finalization) if reference is
	 * regenerated
	 *
	 * @param referenceFilePath
	 * @param exerciseYearString
	 * @param cm
	 * @return -- the content of the referenceFile as a String
	 */
	private String copyReferenceFilesToInputIfNeededAndRead(Path referenceFilePath, String exerciseYearString,
			IConfigurationManager cm) {
		var parentPath = referenceFilePath.getParent();
		var inputPath = Path.of(cm.getAsString(Key.PATH_EXERCISES), exerciseYearString, exerciseDateString, "input");
		try (Stream<Path> stream = Files.list(parentPath)) {
			var refFiles = stream.filter(Files::isRegularFile).toList();
			for (var refFile : refFiles) {
				var fileName = refFile.getFileName().toString();
				var inputFilePath = Path.of(inputPath.toString(), fileName);
				var inputFile = inputFilePath.toFile();
				var fileTypeName = "other";
				fileTypeName = (fileName.endsWith("-reference.json")) ? "reference" : fileTypeName;
				fileTypeName = (fileName.endsWith("-instructions.txt")) ? "instruction" : fileTypeName;
				if (inputFile.exists()) {
					logger.info(fileTypeName + " file: " + fileName + " already exists in input, skipping");
				} else {
					Files.copy(refFile, inputFilePath);
					logger.info(fileTypeName + " file: " + fileName + fileName + " copied to input");
				}
			}
		} catch (Exception e) {
			logger.error("Exception copying files for: " + referenceFilePath.toString() + ", " + e.getMessage());
		}

		var refFilePath = Path.of(inputPath.toString(), exerciseDateString + "-reference.json");
		var jsonString = (String) null;
		try {
			jsonString = Files.readString(refFilePath);
		} catch (Exception e) {
			logger.error("Exception reading reference file: " + refFilePath.toString() + ", " + e.getMessage());
		}
		return jsonString;
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	private void addDatedLogger(IConfigurationManager cm) {
		// Get the LoggerContext
		LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();

		// Create a PatternLayoutEncoder
		PatternLayoutEncoder encoder = new PatternLayoutEncoder();
		encoder.setContext(loggerContext);
		encoder.setPattern("%d{HH:mm:ss.SSS} %-5level %class{0}.%M - %msg%n");
		encoder.start();

		// Create a FileAppender
		FileAppender fileAppender = new FileAppender();
		fileAppender.setContext(loggerContext);
		fileAppender.setAppend(false);

		var date = LocalDate.parse(exerciseDateString);
		var exerciseYear = date.getYear();
		var exerciseYearString = String.valueOf(exerciseYear);

		var exercisesPathName = cm.getAsString(Key.PATH_EXERCISES);
		var exercisePath = Path.of(exercisesPathName, exerciseYearString, exerciseDateString);
		var exercisePathName = exercisePath.toString();
		var outputPath = Path.of(exercisePathName, "output");
		FileUtils.deleteDirectory(outputPath);
		FileUtils.makeDirIfNeeded(outputPath.toString());
		var outputPathName = outputPath.toString();
		var logPath = Path.of(outputPathName, exerciseDateString + "-log.txt");
		fileAppender.setFile(logPath.toString());

		fileAppender.setEncoder(encoder);
		fileAppender.start();

		// Cast to Logback's Logger to access addAppender()
		var rootLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		rootLogger.addAppender(fileAppender);
	}

	/**
	 * return a date string if passed a known symbolic value
	 *
	 * @param input
	 * @param cm
	 * @return
	 */
	private String parse(String input, IConfigurationManager cm) {
		if (input == null) {
			logger.error("Can not parse exerciseDate: " + input);
			System.exit(1);
		}

		var date = LocalDate.now();

		final var knownSet = Set.of("last", "current", "today", "this", "next");
		var s = input.toLowerCase();
		if (!knownSet.contains(s)) {
			try {
				date = LocalDate.parse(input);
			} catch (Exception e) {
				logger.error("Can not parse exerciseDate: " + input);
				System.exit(1);
			}
		}
		var scheduleManager = new ScheduleManager(cm);
		checkResult = scheduleManager.check(date);

		if (s.equals("last")) {
			if (checkResult.lastOutput() == null) {
				logger.error("No exercise scheduled for: " + input);
				System.exit(1);
			}
			scheduleRecord = checkResult.lastOutput();

			if (!scheduleRecord.isPractice()) {
				logger.error("Last exercise date: " + scheduleRecord.date().toString() + " not a practice type");
				System.exit(1);
			}
		} else if (s.equals("next")) {
			if (checkResult.nextOutput() == null) {
				logger.error("No exercise scheduled for: " + input);
				System.exit(1);
			}
			scheduleRecord = checkResult.nextOutput();
		} else {
			if (checkResult.thisOuput() == null) {
				logger.error("No exercise scheduled for: " + input);
				System.exit(1);
			}
			scheduleRecord = checkResult.thisOuput();
		}

		return scheduleRecord.date().toString();
	}

	private void checkSourceOfTruthNextExercise(String nextExerciseDateString, String instructionText)
			throws IOException {
		if (!enableFinalize) {
			logger.info("sourceOfTruth: skipping because not finalizing");
			return;
		}

		var sotRootString = cm.getAsString(Key.PATH_SOURCE_OF_TRUTH);
		if (sotRootString == null || sotRootString.isBlank()) {
			logger.info("sourceOfTruth: skipping because" + Key.PATH_SOURCE_OF_TRUTH.toString() + " not defined");
			return;
		}

		var exerciseYear = nextExerciseDateString.substring(0, 4);
		var sotPath = Path.of(sotRootString, exerciseYear, nextExerciseDateString,
				nextExerciseDateString + "-instructions.txt");
		var sotInstructionText = Files.readString(sotPath);

		if (sotInstructionText.equals(instructionText)) {
			logger.info("sourceOfTruth: next instructions comparison perfect");
			return;
		}

		logger.error("sourceOfTruth does not match local next instructions, exiting");
		System.exit(1);

	}

	private void checkSourceOfTruthThisExercise(Path instructionsDirPath) throws Exception {
		var localReferencePath = Path.of(instructionsDirPath.toString() + "-reference.json");
		var localReferenceContent = Files.readString(localReferencePath);

		var localInstructionsPath = Path.of(instructionsDirPath + "-instructions.txt");
		var localInstructionsContent = Files.readString(localInstructionsPath);

		if (!enableFinalize) {
			logger.info("sourceOfTruth: skipping because not finalizing");
			return;
		}

		var sotRootString = cm.getAsString(Key.PATH_SOURCE_OF_TRUTH);
		if (sotRootString == null || sotRootString.isBlank()) {
			logger.info("sourceOfTruth: skipping because" + Key.PATH_SOURCE_OF_TRUTH.toString() + " not defined");
			return;
		}

		var exerciseYear = exerciseDateString.substring(0, 4);
		var sotPath = Path.of(sotRootString, exerciseYear, exerciseDateString, exerciseDateString);
		var sotInstructionText = Files.readString(Path.of(sotPath.toString() + "-instructions.txt"));
		if (!sotInstructionText.equals(localInstructionsContent)) {
			logger.error("sourceOfTruth does not match local instructions.txt, exiting");
			System.exit(1);
		}

		var sotReferenceJson = Files.readString(Path.of(sotPath.toString() + "-reference.json"));
		if (!sotReferenceJson.equals(localReferenceContent)) {
			logger.error("sourceOfTruth does not match local reference.json, exiting");
			System.exit(1);
		}

		logger.info("sourceOfTruth: current instructions and reference comparison perfect");
		return;
	}

}
