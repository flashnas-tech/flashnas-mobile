type NativeChannel = {postMessage(message: string): void; onmessage: (event: {data: string}) => void};
const channel = (window as unknown as {MiniNative?: NativeChannel}).MiniNative;
// Allow the server default 30-second operation deadline to return its result.
const HOST_REPLY_TIMEOUT_MS = 45_000;
let sequence = 0;
const pending = new Map<string, {resolve: (value: any) => void; reject: (error: Error) => void; timer: number}>();
if (channel) channel.onmessage = ({data}) => {
  let response; try { response = JSON.parse(data); } catch { return; }
  const item = pending.get(response.id); if (!item) return;
  clearTimeout(item.timer); pending.delete(response.id);
  if (response.error) item.reject(new Error(response.error.code)); else item.resolve(response.result);
};
export function host(operation: string, params: Record<string, unknown> = {}): Promise<any> {
  if (!channel) return Promise.reject(new Error('host_unavailable'));
  const id = `r${++sequence}`;
  return new Promise((resolve, reject) => {
    // Shared joins include a source check, target confirmation, engine startup and enrollment.
    const sharedJoin=operation==='rpc'&&params.confirmPropagation===true&&
      (params.method==='sync.configure'||params.method==='sync.localJoin');
    const timer = window.setTimeout(() => { pending.delete(id); reject(new Error('timeout')); }, operation==='rpc'&&['sync.localDirectories','sync.localImport','sync.localExport'].includes(String(params.method))?10*60_000:sharedJoin?180_000:HOST_REPLY_TIMEOUT_MS);
    pending.set(id, {resolve, reject, timer});
    channel.postMessage(JSON.stringify({id, operation, params}));
  });
}
export const rpc = (method: string, params: Record<string, unknown> = {}) => host('rpc', {method, ...params});
window.addEventListener('pagehide', () => { for (const item of pending.values()) {clearTimeout(item.timer);item.reject(new Error('closed'));} pending.clear(); });
