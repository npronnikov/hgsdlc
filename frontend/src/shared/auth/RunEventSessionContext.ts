import { createContext } from 'react';

/** An authenticated session identity, without credentials or an access token. */
export const RunEventSessionContext = createContext<string | null>(null);
