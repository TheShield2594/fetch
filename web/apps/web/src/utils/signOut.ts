import { api } from "../api";

/**
 * Signs the account out on this device: asks the API to end the session, then
 * hands the app to its signed-out path (`fetch:unauthorized`, App.tsx). Used by
 * the profile menu and the command palette (#1291).
 */
export async function signOut(): Promise<void> {
  try {
    await api.logout();
  } catch {
    // Signed out on this device regardless; the server forgets the session
    // when it next expires.
  } finally {
    window.dispatchEvent(new Event("fetch:unauthorized"));
  }
}
