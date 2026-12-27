// XR Comic Viewer - Venera compatible host bridge and result helpers.
// The unmodified Venera runtime above loads this bridge after itself.

Network.sendRequest = async function (method, url, headers, data) {
    let result = await sendMessage({
        method: 'http', http_method: method, url: url, headers: headers, data: data
    });
    if (typeof result === 'string') result = JSON.parse(result);
    if (result && result.error) throw new Error(String(result.error));
    return result;
};

Network.fetchBytes = async function (method, url, headers, data) {
    let result = await sendMessage({
        method: 'http', http_method: method, bytes: true, url: url, headers: headers, data: data
    });
    if (typeof result === 'string') result = JSON.parse(result);
    if (result && result.error) throw new Error(String(result.error));
    if (typeof result.body === 'string') {
        const decoded = Convert.decodeBase64(result.body);
        if (decoded instanceof ArrayBuffer) result.body = decoded;
        else if (ArrayBuffer.isView(decoded)) result.body = decoded.buffer.slice(decoded.byteOffset, decoded.byteOffset + decoded.byteLength);
        else result.body = Uint8Array.from(decoded || []).buffer;
    }
    return result;
};
Network.getCookies = async function (url) {
    const result = await sendMessage({method: 'cookie', function: 'get', url: url});
    return typeof result === 'string' ? JSON.parse(result) : result;
};
Network.setCookies = function (url, cookies) {
    sendMessage({method: 'cookie', function: 'set', url: url, cookies: cookies});
};
Network.deleteCookies = function (url) {
    sendMessage({method: 'cookie', function: 'delete', url: url});
};

// quickjs-kt drops raw ArrayBuffer arguments across the bridge, so normalize
// byte-like values to Int8Array before calling the synchronous host.
const __xrBytes = (value) => {
    try {
        if (value instanceof ArrayBuffer) return new Int8Array(value);
        if (ArrayBuffer.isView && ArrayBuffer.isView(value) && !(value instanceof Int8Array)) {
            return new Int8Array(value.buffer, value.byteOffset, value.byteLength);
        }
    } catch (_) {}
    return value;
};
const __xrConvert = (type, value, extra) => sendMessage(Object.assign({method: 'convert', type: type, value: value}, extra || {}));
Convert.encodeUtf8 = (s) => __xrConvert('utf8', s, {isEncode: true});
Convert.decodeUtf8 = (v) => __xrConvert('utf8', __xrBytes(v), {isEncode: false});
Convert.encodeGbk = (s) => __xrConvert('gbk', s, {isEncode: true});
Convert.decodeGbk = (v) => __xrConvert('gbk', __xrBytes(v), {isEncode: false});
Convert.encodeBase64 = (v) => __xrConvert('base64', __xrBytes(v), {isEncode: true});
Convert.decodeBase64 = (v) => __xrConvert('base64', v, {isEncode: false});
Convert.md5 = (v) => __xrConvert('md5', __xrBytes(v), {isEncode: true});
Convert.sha1 = (v) => __xrConvert('sha1', __xrBytes(v), {isEncode: true});
Convert.sha256 = (v) => __xrConvert('sha256', __xrBytes(v), {isEncode: true});
Convert.sha512 = (v) => __xrConvert('sha512', __xrBytes(v), {isEncode: true});
Convert.hmac = (key, value, hash) => __xrConvert('hmac', __xrBytes(value), {key: __xrBytes(key), hash: hash, isEncode: true});
Convert.hmacString = (key, value, hash) => __xrConvert('hmac', __xrBytes(value), {key: __xrBytes(key), hash: hash, isEncode: true, isString: true});
Convert.decryptAesEcb = (v, key) => __xrConvert('aes-ecb', __xrBytes(v), {key: __xrBytes(key), isEncode: false});
Convert.decryptAesCbc = (v, key, iv) => __xrConvert('aes-cbc', __xrBytes(v), {key: __xrBytes(key), iv: __xrBytes(iv), isEncode: false});
Convert.decryptAesCfb = (v, key, blockSize) => __xrConvert('aes-cfb', __xrBytes(v), {key: __xrBytes(key), blockSize: blockSize, isEncode: false});
Convert.decryptAesOfb = (v, key, blockSize) => __xrConvert('aes-ofb', __xrBytes(v), {key: __xrBytes(key), blockSize: blockSize, isEncode: false});
Convert.hexEncode = (v) => __xrConvert('hex', __xrBytes(v));

// Venera's original timer consumes a Promise from sendMessage. Our host bridge is
// synchronous (all calls run on a dedicated IO worker), so adapt the timer.
setTimeout = function (callback, delay) {
    let remaining = Math.max(0, Math.min(Number(delay) || 0, 10000));
    if (remaining > 0) {
        try { sendMessage({method: 'delay', time: remaining}); } catch (_) {}
    }
    Promise.resolve().then(callback);
    return 0;
};

ComicSource.prototype.loadData = function (dataKey) {
    const raw = sendMessage({method: 'load_data', key: this.key, data_key: dataKey});
    if (typeof raw === 'string' && raw.startsWith('JSON:')) {
        try { return JSON.parse(raw.slice(5)); } catch (_) { return raw.slice(5); }
    }
    return raw;
};
ComicSource.prototype.saveData = function (dataKey, data) {
    sendMessage({method: 'save_data', key: this.key, data_key: dataKey, data: data});
};
ComicSource.prototype.deleteData = function (dataKey) {
    sendMessage({method: 'delete_data', key: this.key, data_key: dataKey});
};
ComicSource.prototype.loadSetting = function (settingKey) {
    return sendMessage({method: 'load_setting', key: this.key, setting_key: settingKey});
};
Object.defineProperty(ComicSource.prototype, 'isLogged', {
    get() { return false; },
    configurable: true,
});
Object.defineProperty(HtmlElement.prototype, 'attributes', {
    get() {
        const raw = sendMessage({method: 'html', function: 'getAttributes', key: this.key, doc: this.doc});
        return typeof raw === 'string' ? JSON.parse(raw) : raw;
    },
    configurable: true,
});

// Models occasionally referenced by newer sources.
if (typeof Chapter === 'undefined') {
    class Chapter {
        constructor(options = {}) {
            this.id = options.id;
            this.title = options.title;
            this.order = options.order;
            this.group = options.group;
            this.external = options.external;
            this.externalUrl = options.externalUrl;
        }
    }
}
if (typeof Category === 'undefined') {
    class Category {
        constructor(options = {}) {
            this.title = options.title;
            this.category = options.category;
        }
    }
}

function __xrNorm(value, depth = 0) {
    if (value === null || value === undefined) return null;
    const t = typeof value;
    if (t === 'function' || t === 'symbol' || t === 'bigint') return null;
    if (t !== 'object') {
        if (t === 'number' && !Number.isFinite(value)) return null;
        return value;
    }
    if (depth > 12) return null;
    if (value instanceof ArrayBuffer) return null;
    if (ArrayBuffer.isView && ArrayBuffer.isView(value)) return null;
    if (value instanceof Date) return value.toISOString();
    if (Array.isArray(value)) {
        const out = [];
        for (const item of value) out.push(__xrNorm(item, depth + 1));
        return out;
    }
    if (value instanceof Map) {
        const out = {};
        for (const [key, item] of value.entries()) out[String(key)] = __xrNorm(item, depth + 1);
        return out;
    }
    if (value instanceof Set) {
        const out = [];
        for (const item of value) out.push(__xrNorm(item, depth + 1));
        return out;
    }
    const out = {};
    for (const key of Object.keys(value)) {
        try { out[key] = __xrNorm(value[key], depth + 1); } catch (_) {}
    }
    return out;
}

function __xrChapters(raw) {
    if (raw === null || raw === undefined) return [];
    const out = [];
    const plain = (x) => x && typeof x === 'object' && !Array.isArray(x) && !(x instanceof Map);
    const add = (key, item, group) => {
        let row;
        if (plain(item)) {
            row = Object.assign({}, __xrNorm(item));
            if (row.id === undefined || row.id === null || row.id === '') row.id = key === null ? '' : String(key);
            if (!row.title) row.title = row.name || row.chapterName || row.subTitle || row.subtitle || '';
            if (row.title === '') row.title = '第 ' + (out.length + 1) + ' 话';
        } else {
            row = {id: key === null ? '' : String(key), title: String(item == null ? '' : item)};
        }
        if (group !== undefined && group !== null) row.group = String(group);
        out.push(row);
    };
    const entries = raw instanceof Map ? Array.from(raw.entries()) : Object.entries(raw);
    for (const [key, item] of entries) {
        if (item instanceof Map) {
            for (const [id, title] of item.entries()) add(String(id), title, key);
        } else if (Array.isArray(item)) {
            for (const chapter of item) {
                if (plain(chapter)) add(chapter.id ?? null, chapter, key);
                else add(null, chapter, key);
            }
        } else if (plain(item) && !('id' in item) && !('title' in item) && !('name' in item)) {
            for (const [id, title] of Object.entries(item)) add(String(id), title, key);
        } else {
            add(String(key), item);
        }
    }
    if (out.length > 0 && out.every(c => Number.isFinite(Number(c.order)) && c.order !== null && c.order !== '')) {
        const seen = new Set(out.map(c => Number(c.order)));
        if (seen.size > 1) out.sort((a, b) => Number(a.order) - Number(b.order));
    }
    out.forEach((c, i) => { if (!c.group) c.group = ''; c._order = i; });
    return out;
}

function __xrAsList(raw) {
    if (!raw) return [];
    if (Array.isArray(raw)) return raw;
    if (raw.comics && Array.isArray(raw.comics)) return raw.comics;
    if (raw instanceof Map) return Array.from(raw.values());
    if (typeof raw === 'object') {
        const out = [];
        for (const v of Object.values(raw)) {
            if (Array.isArray(v)) out.push(...v);
            else if (v && Array.isArray(v.comics)) out.push(...v.comics);
        }
        return out;
    }
    return [];
}

async function __xrSearch(src, keyword, page) {
    const search = src.search;
    if (!search) throw new Error('该漫画源不支持搜索');
    const defs = typeof search.optionList === 'function' ? await search.optionList.call(src) : search.optionList;
    const options = (Array.isArray(defs) ? defs : []).map(field => {
        let value = field && field.default !== undefined && field.default !== null ? field.default : (field && field.defaultValue);
        if (value === undefined || value === null) {
            const first = field && field.options && field.options[0];
            if (first === undefined || first === null) return null;
            if (typeof first === 'object') value = first.value !== undefined ? first.value : first.key;
            else {
                const s = String(first);
                const at = s.indexOf('-');
                value = at < 0 ? s : s.slice(0, at);
            }
        }
        if (Array.isArray(value)) return JSON.stringify(value);
        return value === null || value === undefined ? null : String(value);
    });
    let result;
    if (typeof search.load === 'function') result = await search.load.call(src, keyword, options, page || 1);
    else if (typeof search.loadNext === 'function') result = await search.loadNext.call(src, keyword, options, null);
    else throw new Error('该漫画源未实现搜索接口');
    if (Array.isArray(result)) return {comics: result, maxPage: 1};
    return {comics: __xrAsList(result), maxPage: Number(result && result.maxPage) || 1};
}

async function __xrExplore(src, index, page) {
    const list = src.explore;
    if (!Array.isArray(list) || !list[index]) throw new Error('该漫画源没有这个发现栏目');
    const entry = list[index];
    const type = entry.type || 'multiPageComicList';
    const input = (type === 'singlePageWithMultiPart' || type === 'multiPartPage') ? null : (page || 1);
    let result;
    if (typeof entry.load === 'function') result = await entry.load.call(src, input);
    else if (typeof entry.loadNext === 'function') result = await entry.loadNext.call(src, null);
    else if (typeof entry.loadPage === 'function') result = await entry.loadPage.call(src, input);
    else throw new Error('该发现栏目未实现加载函数');
    let comics = __xrAsList(result);
    if (comics.length === 0 && result && typeof result === 'object' && !Array.isArray(result) && !(result instanceof Map)) {
        for (const v of Object.values(result)) {
            if (v && typeof v === 'object' && Array.isArray(v.comics)) comics.push(...v.comics);
        }
    }
    let maxPage = 1;
    if (result && typeof result === 'object' && !Array.isArray(result)) {
        maxPage = Number(result.maxPage) || 1;
    }
    return {comics: comics, maxPage: maxPage > 0 ? maxPage : 1};
}

async function __xrComicInfo(src, id) {
    if (!src.comic || typeof src.comic.loadInfo !== 'function') throw new Error('该漫画源未实现详情接口');
    const raw = await src.comic.loadInfo.call(src, id);
    if (!raw) throw new Error('作品不存在或源站没有返回数据');
    const out = {};
    for (const key of Object.keys(raw)) {
        if (key === 'chapters') continue;
        out[key] = raw[key];
    }
    out.chapters = __xrChapters(raw.chapters);
    if ((out.title === undefined || out.title === '') && out.name) out.title = out.name;
    return out;
}

function __xrImageHeaders(raw, cfg) {
    const h = {};
    if (raw && typeof raw === 'object') {
        const rh = raw.headers;
        if (rh instanceof Map) for (const [k, v] of rh.entries()) h[String(k)] = String(v);
        else if (rh && typeof rh === 'object') for (const k of Object.keys(rh)) h[k] = String(rh[k]);
    }
    if (cfg && cfg.headers) {
        if (cfg.headers instanceof Map) for (const [k, v] of cfg.headers.entries()) h[String(k)] = String(v);
        else for (const k of Object.keys(cfg.headers)) h[k] = String(cfg.headers[k]);
    }
    return h;
}

async function __xrChapterPages(src, comicId, epId) {
    if (!src.comic || typeof src.comic.loadEp !== 'function') throw new Error('该漫画源未实现章节图片接口');
    const ep = await src.comic.loadEp.call(src, comicId, epId === '' ? null : epId);
    const rawImages = ep && (ep.images || ep.pages || ep);
    if (!Array.isArray(rawImages)) throw new Error('源站没有返回图片列表');
    const hook = src.comic.onImageLoad;
    const out = [];
    for (const raw of rawImages) {
        let rawUrl = typeof raw === 'string' ? raw : (raw && raw.url ? String(raw.url) : '');
        if (!rawUrl) continue;
        let cfg = {};
        if (typeof hook === 'function') {
            try { cfg = await hook.call(src, rawUrl, comicId, epId === '' ? null : epId); } catch (e) { cfg = {}; }
        }
        cfg = cfg || {};
        const headers = __xrImageHeaders(raw, cfg);
        out.push({
            url: cfg.url ? String(cfg.url) : rawUrl,
            headers: __xrNorm(headers),
            modifyImage: cfg.modifyImage ? String(cfg.modifyImage) : null,
        });
    }
    return {images: out};
}

async function __xrThumbs(src, urls) {
    const out = [];
    const thumbHook = src.comic && src.comic.onThumbnailLoad;
    const imgHook = src.comic && src.comic.onImageLoad;
    for (const rawUrl of urls) {
        let cfg = {};
        try {
            if (typeof thumbHook === 'function') cfg = await thumbHook.call(src, rawUrl);
            else if (typeof imgHook === 'function') cfg = await imgHook.call(src, rawUrl, null, null);
        } catch (_) { cfg = {}; }
        cfg = cfg || {};
        out.push({url: cfg.url ? String(cfg.url) : String(rawUrl), headers: __xrImageHeaders(null, cfg)});
    }
    return out;
}

async function __xrComments(src, comicId, subId, page) {
    if (!src.comic || typeof src.comic.loadComments !== 'function') return {comments: [], maxPage: 1};
    const r = await src.comic.loadComments.call(src, comicId, subId || null, page || 1, null);
    return {comments: __xrAsList(r), maxPage: Number(r && r.maxPage) || (page || 1)};
}

async function __xrInit(src) {
    if (typeof src.init === 'function') await src.init();
    return true;
}

async function __xrEnsureInit(src) {
    if (globalThis.__xrInited) return;
    globalThis.__xrInited = true;
    if (typeof src.init === 'function') {
        try { await src.init(); } catch (e) { log('warning', 'init', String(e && e.message ? e.message : e)); }
    }
}

globalThis.__xrHelpers = {__xrNorm, __xrChapters, __xrSearch, __xrExplore, __xrComicInfo, __xrChapterPages, __xrThumbs, __xrComments, __xrInit, __xrEnsureInit};
