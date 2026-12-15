/**
 * Server copy of src/components/FeatureOverlays.tsx → pickOverlayConfigs (functions can't
 * import from src/). Keep the two in step: GLOBAL wins while enabled; otherwise a
 * feature's own selected devices.
 */
export function pickOverlayConfigs(globalConfig: any, deviceConfig: any, deviceId: string) {
  const globalIsActive = globalConfig?.enabled && typeof globalConfig.message === 'string' && globalConfig.message.trim();
  const selectedForThisDevice = Array.isArray(deviceConfig?.deviceIds) && deviceConfig.deviceIds.includes(deviceId);
  const activeConfig = globalIsActive ? globalConfig : selectedForThisDevice ? deviceConfig : null;
  const scrolling = activeConfig?.enabled && typeof activeConfig.message === 'string' && activeConfig.message.trim() ? strip(activeConfig) : null;
  const pick = (key: 'frame' | 'cube' | 'mascot' | 'footer' | 'squeeze') => {
    const selected = Array.isArray(deviceConfig?.[key]?.deviceIds) && deviceConfig[key].deviceIds.includes(deviceId) ? deviceConfig[key] : null;
    const g = globalConfig?.[key];
    const active = g?.enabled ? g : selected;
    return active?.enabled ? active : null;
  };
  const selectedQr = Array.isArray(deviceConfig?.qr?.deviceIds) && deviceConfig.qr.deviceIds.includes(deviceId) ? deviceConfig.qr : null;
  const globalQr = globalConfig?.qr;
  const useDeviceQr = !globalQr?.enabled && !!selectedQr?.enabled;
  const activeQr = globalQr?.enabled ? globalQr : selectedQr;
  return { scrolling, frame: pick('frame'), cube: pick('cube'), mascot: pick('mascot'), footer: pick('footer'), squeeze: pick('squeeze'), qr: activeQr?.enabled ? { ...activeQr, deviceScope: useDeviceQr } : null };
}

/** The ticker lives at the top of the doc next to the other features; send only ticker fields. */
function strip(c: any) {
  const { frame, cube, mascot, qr, footer, squeeze, updatedAt, businessId, ...rest } = c || {};
  return rest;
}
