/**
 * Copies diagnostic bundle JSON to the clipboard when host responds.
 */

export async function copyDiagnosticsBundle(bundle) {
  const text = JSON.stringify(bundle, null, 2);
  if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
    await navigator.clipboard.writeText(text);
    return true;
  }
  return false;
}
