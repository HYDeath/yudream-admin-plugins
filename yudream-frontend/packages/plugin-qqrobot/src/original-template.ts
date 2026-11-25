export interface OriginalTemplate {
  preview: string
  form: string
  servers: { id: string, name: string, online: string, edition: string, players: { name: string }[] }[]
  snapshots: { serverId: string, serverName: string, tps?: string, mspt?: string, heapUsedMiB?: number, online?: number, onlinePlayers?: string[] }[]
}

function scriptJson(value: unknown) {
  return JSON.stringify(value).replace(/</g, '\\u003c').replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029')
}

export function originalDocument(template: OriginalTemplate, kind: 'form' | 'preview', id: string,
  options: Record<string, unknown>, nonce: string) {
  const assets = window.location.origin + '/api/plugins/qqrobot/template-assets/'
  const previewDocument = kind === 'form' ? originalDocument(template, 'preview', id, options, '') : ''
  const state = scriptJson({ nonce, servers: template.servers, snapshots: template.snapshots, options, assets, id, previewDocument })
  const bootstrap = `
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' ${assets}; style-src 'unsafe-inline' ${assets}; font-src ${assets}; img-src https: data: blob:; connect-src https:; frame-src about:; form-action 'none'; base-uri 'none'">
<script>
(() => {
  const state = ${state};
  const serverRows = new Map(state.servers.map(row => [row.id, row]));
  const snapshots = new Map(state.snapshots.map(row => [row.serverId, row]));
  for (const row of snapshots.values()) {
    if (!serverRows.has(row.serverId)) serverRows.set(row.serverId, {
      name: row.serverName, online: row.online, players: (row.onlinePlayers || []).map(name => ({name}))
    });
  }
  const servers = [...serverRows].map(([token, row]) => ({
    token, server_name: row.name, name: row.name, is_online: snapshots.has(token) || Number(row.online) > 0
  }));
  window.__yudreamTemplatePath = '/template/proxy/' + state.id + '/';
  window.__yudreamAssetBase = state.assets;
  window.__yudreamPreviewDocument = state.previewDocument;
  window.addEventListener('DOMContentLoaded', () => {
    const preview = document.getElementById('previewFrame');
    if (preview) {
      preview.setAttribute('sandbox','allow-scripts');
      preview.srcdoc = window.__yudreamPreviewDocument;
    }
  });
  if (state.id !== 'easybot-statistics') window.__internal_get_context = async () => ({type:'papi_query'});
  const request = window.fetch.bind(window);
  const cache = new Map();
  let activeOptions = state.options;
  const reply = data => Promise.resolve(new Response(JSON.stringify(data), {
    headers: {'Content-Type': 'application/json'}
  }));
  const writes = new Map();
  let sequence = 0;
  window.addEventListener('message', event => {
    const message = event.data;
    if (event.source !== window.parent || message?.nonce !== state.nonce) return;
    const finish = writes.get(message.requestId);
    if (finish) {
      writes.delete(message.requestId);
      if (typeof message.previewDocument === 'string') window.__yudreamPreviewDocument = message.previewDocument;
      finish(new Response(null, {status: message.ok ? 204 : 500}));
    }
  });
  window.fetch = (target, init = {}) => {
    const url = String(target);
    const prefix = '/template/api/' + state.id + '/';
    if (!url.startsWith(prefix)) {
      const parsed = new URL(url, state.assets);
      if (parsed.protocol !== 'https:' || parsed.origin === new URL(state.assets).origin) {
        return Promise.reject(new Error('Unsupported template request'));
      }
      return request(parsed.href, {...init, credentials:'omit', referrerPolicy:'no-referrer'});
    }
    const [route, query] = url.slice(prefix.length).split('?');
    const body = init.body ? JSON.parse(init.body) : {};
    if (route === 'servers') return reply(servers);
    if (route === 'players') {
      const row = serverRows.get(body.from_server_token);
      return reply({players: row?.players || [], online_count: Number(row?.online || 0)});
    }
    if (route === 'placeholder') {
      const server = snapshots.get(body.context?.from_server_token);
      const metrics = {
        '%server_tps_1%':server?.tps, '%server:tps%':server?.tps,
        '%spark_tickduration_10s%':server?.mspt,'%server:mspt%':server?.mspt,
        '%server_ram_used%':server?.heapUsedMiB,'%server:used_ram%':server?.heapUsedMiB,
        '%server_online%':server?.online,'%server:online%':server?.online
      };
      const values = String(body.text || '').split('|::EASYBOT_SERVER_PERF::|').map(key => metrics[key] ?? '--');
      return reply({data: values.length === 1 ? String(values[0]) : values.map(String)});
    }
    if (route === 'options') {
      const key = body.key || new URLSearchParams(query).get('key');
      const isSettings = typeof key === 'string' && /_settings_v1$/.test(key);
      if (init.method !== 'POST') return reply(isSettings ? activeOptions : cache.get(key) ?? null);
      const value = JSON.parse(body.value ?? 'null');
      if (!isSettings) {
        cache.set(key, value);
        return reply({});
      }
      if (!state.nonce) return reply({});
      return new Promise(resolve => {
        const requestId = ++sequence;
        writes.set(requestId, response => {
          clearTimeout(timeout);
          if (response.ok) activeOptions = value;
          resolve(response);
        });
        const timeout = setTimeout(() => {
          writes.delete(requestId);
          resolve(new Response(null, {status: 504}));
        }, 12000);
        parent.postMessage({type:'yudream-template-save', requestId, nonce:state.nonce, options:value}, '*');
      });
    }
    return reply({});
  };
})();
</script>
`
  return template[kind].replaceAll('__ASSETS__', assets).replace('<!-- YUDREAM_BOOTSTRAP -->', () => bootstrap)
}
