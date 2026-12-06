// Shared handle so the node-appwrite shim (legacy/node_modules/node-appwrite) reaches the emulator.
let current = null;
export const setEmulator = (e) => { current = e; };
export const getEmulator = () => { if (!current) throw new Error('emulator not initialised'); return current; };
