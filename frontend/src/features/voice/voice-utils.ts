import { ApiError } from '@/api/http-client';
import { AudioEngineError } from '@/lib/audio/audio-engine';

export const EMPTY_TRANSCRIPT_MESSAGE =
  'В этой сцене не было распознанных реплик, разбор не запущен';

export const WORKLET_UNSUPPORTED_MESSAGE =
  'Этот браузер не поддерживает голосовую сцену: нужен AudioWorklet. Откройте страницу в современном браузере.';

export function isAudioWorkletSupported(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof AudioContext !== 'undefined' &&
    typeof AudioWorkletNode !== 'undefined'
  );
}

/** Same-origin WebSocket URL for a voice scene. */
export function voiceWsUrl(sessionId: string): string {
  const scheme = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${scheme}//${window.location.host}/ws/voice/${encodeURIComponent(sessionId)}`;
}

export function voiceStartErrorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    switch (error.status) {
      case 503:
        return 'Голосовая сцена недоступна: не настроен ключ Gemini. Остальные разделы подготовки продолжают работать.';
      case 401:
        return 'Сессия истекла. Войдите снова и повторите запуск сцены.';
      case 404:
        return 'Персонаж или кампания не найдены. Возможно, ссылка устарела.';
      case 409:
        return 'Голосовая сцена уже запущена или конфликтует с текущим состоянием. Обновите страницу и попробуйте ещё раз.';
      case 429:
        return 'Слишком много запросов. Подождите минуту и повторите.';
      default:
        return error.problem?.detail ?? 'Не удалось начать голосовую сцену. Попробуйте ещё раз.';
    }
  }
  if (error instanceof AudioEngineError) {
    switch (error.code) {
      case 'microphone':
        return 'Не удалось получить доступ к микрофону. Разрешите доступ в настройках браузера и попробуйте ещё раз.';
      case 'unsupported':
      case 'worklet':
        return WORKLET_UNSUPPORTED_MESSAGE;
      case 'websocket':
      case 'connection':
        if (error.wsCloseCode === 1006) {
          return 'Не удалось подключиться к голосовой сцене (ошибка WebSocket 1006). Проверьте соединение и попробуйте ещё раз.';
        }
        if (error.wsCloseCode === 1003) {
          return 'Сервер отклонил аудиопоток (код 1003). Попробуйте ещё раз.';
        }
        if (error.wsCloseCode === 1011) {
          return 'Голосовая сцена завершилась с ошибкой на сервере. Попробуйте ещё раз.';
        }
        return 'Не удалось подключиться к голосовой сцене. Попробуйте ещё раз.';
    }
  }
  return 'Не удалось начать голосовую сцену. Попробуйте ещё раз.';
}

export function voiceSocketCloseMessage(code: number): string {
  if (code === 1006) {
    return 'Соединение с голосовой сценой неожиданно оборвалось. Транскрипт сохранён, начните новую сцену.';
  }
  if (code === 1011) {
    return 'Голосовая сцена завершилась из-за ошибки сервера. Транскрипт сохранён, начните новую сцену.';
  }
  if (code === 1003) {
    return 'Сервер отклонил аудиопоток. Начните новую сцену.';
  }
  return `Соединение с голосовой сценой закрыто (код ${code}). Начните новую сцену.`;
}

export function voiceConnectionLabel(state: string): string {
  switch (state) {
    case 'connecting':
      return 'Подключение к сцене…';
    case 'live':
      return 'Сцена идёт';
    case 'reconnecting':
      return 'Соединение восстанавливается…';
    case 'error':
      return 'Ошибка соединения';
    default:
      return 'Ожидание';
  }
}
