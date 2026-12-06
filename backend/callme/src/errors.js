// ClientError carries a stable `code` the Android app already understands (V39 contract).
export class ClientError extends Error {
  constructor(message, status = 400, code = 'VALIDATION_ERROR') {
    super(message);
    this.status = status;
    this.code = code;
  }
}
export const fail = (message, status, code) => { throw new ClientError(message, status, code); };
