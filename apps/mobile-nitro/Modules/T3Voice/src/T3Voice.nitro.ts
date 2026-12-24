import { Android, iOS, type HybridObject } from "nitro-core";

export * from "#nitro/T3Voice";

export interface VoiceRecordingSample {
  readonly durationMillis: number;
  /** Average power in dBFS, about -160 (silence) to 0. */
  readonly metering: number;
}

/** An audio input route reported by the OS (port types match apps/mobile's microphonePriority). */
export interface VoiceAudioInput {
  readonly uid: string;
  readonly name: string;
  readonly type: string;
}

/** The prepared language or the transcript, or the code of a failure `voiceSession.ts` words. */
export interface GoogleSpeechResult {
  readonly value?: string;
  readonly failure?: string;
}

/**
 * Dictation for the composer: a recorder, PCM decoder, audio route picker, and on-device speech
 * from Apple (iOS 26+) or Google's ML Kit (Android 12+).
 */
@iOS({ language: "swift", implementation: { className: "HybridT3Voice" } })
@Android({ language: "kotlin", implementation: { className: "HybridT3Voice" } })
export declare class T3Voice extends HybridObject {
  public constructor();

  /** `granted`, `denied` (Settings only) or `undetermined`. */
  microphonePermission(): string;
  /** Asks once; resolves whether access is granted. */
  requestMicrophonePermission(): Promise<boolean>;

  /** Activates the recording audio session so external/Bluetooth routes can be queried and selected. */
  configureRecordingSession(allowBluetooth: boolean): Promise<void>;
  /** Connected microphone inputs; on iOS, call after `configureRecordingSession` to include Bluetooth/wired routes. */
  availableInputs(): VoiceAudioInput[];
  /** Routes recording to `uid` (empty string resets to system default). */
  setPreferredInput(uid: string): Promise<void>;
  /** Keeps the display awake while recording. */
  setKeepAwake(enabled: boolean): void;

  /** Prepares a new recording file; resolves its path. */
  prepareRecording(): Promise<string>;
  /** Starts capturing into the prepared file until `stopRecording`. */
  startRecording(): void;
  stopRecording(): Promise<void>;
  /** The live recording's length and level, or `undefined` when not capturing. */
  sampleRecording(): VoiceRecordingSample | undefined;
  /** Deactivates the record session so other audio resumes. */
  releaseRecording(): Promise<void>;
  deleteRecording(path: string): void;
  /** Original recording bytes for hosts accepting the native format. */
  readRecording(path: string): Promise<ArrayBuffer>;
  /** Decodes a finished recording file into 16 kHz mono signed 16-bit little-endian PCM bytes. */
  decodeRecording(path: string): Promise<ArrayBuffer>;

  /** Whether this device has Apple's on-device transcriber. Languages are known only after prepare. */
  isAppleSpeechAvailable(): boolean;
  /**
   * Whether on-device transcription can run: `isAppleSpeechAvailable` on iOS; on Android, whether
   * ML Kit has or offers a model for one of the user's languages, which an emulator image lacks.
   */
  hasOnDeviceSpeech(): Promise<boolean>;
  /** The user's preferred languages, most preferred first. */
  preferredLocales(): string[];
  /** Installs the model for `locale` if needed; resolves the matched locale, or undefined when unsupported. */
  prepareAppleSpeech(locale: string): Promise<string | undefined>;
  transcribeWithAppleSpeech(path: string, locale: string): Promise<string>;

  /** Installs ML Kit's model for `locale` if needed. Neither value nor failure means unsupported. */
  prepareGoogleSpeech(locale: string): Promise<GoogleSpeechResult>;
  /**
   * Transcribes in the prepared `locale`: the recording started next when `live`, else the finished
   * file at `path`, which takes as long as the recording because ML Kit reads in real time.
   */
  transcribeWithGoogleSpeech(
    path: string,
    locale: string,
    live: boolean,
  ): Promise<GoogleSpeechResult>;
  /** Stops the running Google speech call, whose promise then rejects. */
  cancelGoogleSpeech(): void;
}
