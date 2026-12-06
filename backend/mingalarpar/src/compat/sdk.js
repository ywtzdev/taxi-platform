// Keep the real SDK contracts; route undici's transport in-process too.
import { Client as SDKClient, AppwriteException } from 'node-appwrite';
export { Databases, Query, ID } from 'node-appwrite';
export class Client extends SDKClient {
  async call(method, url, headers = {}, params = {}) {
    if (!String(url).startsWith(this.config.endpoint + '/')) throw new Error('Unexpected SDK endpoint');
    const { uri, options } = this.prepareRequest(method, url, headers, params);
    const response = await globalThis.fetch(uri, options);
    const raw = await response.text();
    const data = raw ? JSON.parse(raw) : {};
    if (!response.ok) throw new AppwriteException(data.message, response.status, data.type, raw);
    return data;
  }
}
