export class ApiError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}

const AI_PROVIDER_STORAGE_KEY = 'orbit_ai_provider';
const GEMINI_API_KEY_STORAGE_KEY = 'orbit_gemini_api_key';

export function getAiSettings() {
  if (typeof window === 'undefined' || !window.localStorage) {
    return { provider: 'default', apiKey: '' };
  }
  try {
    const provider = window.localStorage.getItem(AI_PROVIDER_STORAGE_KEY) === 'byok' ? 'byok' : 'default';
    const apiKey = window.localStorage.getItem(GEMINI_API_KEY_STORAGE_KEY) || '';
    return { provider, apiKey };
  } catch {
    return { provider: 'default', apiKey: '' };
  }
}

export function saveAiSettings({ provider, apiKey }) {
  if (typeof window === 'undefined' || !window.localStorage) return;
  try {
    window.localStorage.setItem(AI_PROVIDER_STORAGE_KEY, provider === 'byok' ? 'byok' : 'default');
    window.localStorage.setItem(GEMINI_API_KEY_STORAGE_KEY, (apiKey || '').trim());
  } catch {
    // Ignore storage failures (private mode / quota exceeded)
  }
}

export function byokHeaders() {
  const { provider, apiKey } = getAiSettings();
  if (provider === 'byok' && apiKey) {
    return { 'X-Gemini-Api-Key': apiKey };
  }
  return {};
}

export async function api(path, options = {}) {
  let response;
  const isFormData = typeof FormData !== 'undefined' && options.body instanceof FormData;
  const headers = isFormData
    ? { ...byokHeaders(), ...options.headers }
    : { 'Content-Type': 'application/json', ...byokHeaders(), ...options.headers };

  try {
    response = await fetch(`/api${path}`, {
      credentials: 'include',
      ...options,
      headers,
    });
  } catch {
    throw new ApiError('Cannot reach the Orbit server. Please check if the backend is running.', 0);
  }
  if (response.status === 204) return null;
  let data;
  try {
    data = await response.json();
  } catch {
    throw new ApiError('The server returned an unreadable response. Please try again.', response.status);
  }
  if (!response.ok) {
    const detail = Array.isArray(data.detail)
      ? data.detail.map((item) => item.msg).join(' ')
      : data.detail;
    throw new ApiError(detail || 'The request failed. Please try again.', response.status);
  }
  return data;
}
