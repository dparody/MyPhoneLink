'use strict';

const paths = {
  home: 'M3 10l9-7 9 7v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z M9 21v-7h6v7',
  gallery:
    'M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M3 17l5-5 4 4 3-3 6 6 M15 8h.01',
  files:
    'M3 18V6a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z',
  apps: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  messages:
    'M20 4H4a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h3l-1 4 6-4h8a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2z M7 9h10 M7 13h7',
  call: 'M8 3l3 5-3 2a13 13 0 0 0 6 6l2-3 5 3v2a3 3 0 0 1-3 3C10 20 4 14 3 6a3 3 0 0 1 3-3z',
  contacts:
    'M17 20H7a2 2 0 0 1-2-2v-1c0-2 3-4 7-4s7 2 7 4v1a2 2 0 0 1-2 2z M12 4a3 3 0 1 1 0 6 3 3 0 0 1 0-6z',
  wifi: 'M2 8a16 16 0 0 1 20 0 M5 12a11 11 0 0 1 14 0 M8 16a6 6 0 0 1 8 0 M12 20h.01',
  power: 'M12 2v10 M6 6a8 8 0 1 0 12 0',
  plus: 'M12 5v14 M5 12h14',
  close: 'M6 6l12 12 M18 6L6 18',
  phone:
    'M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2z M12 18h.01',
  right: 'M9 5l7 7-7 7',
  refresh: 'M20 11a8 8 0 1 0-2 7 M20 5v6h-6',
  upload: 'M12 16V3 M7 8l5-5 5 5 M4 15v5h16v-5',
  download: 'M12 3v13 M7 11l5 5 5-5 M4 17v4h16v-4',
  trash: 'M3 6h18 M9 6V3h6v3 M5 6l1 15h12l1-15 M10 10v7 M14 10v7',
  video: 'M3 6h13v12H3z M16 10l5-3v10l-5-3',
  unlock: 'M5 10h14v11H5z M8 10V7a4 4 0 0 1 7.8-1',
};

function icon(name) {
  const el = document.createElement('i');
  el.dataset.icon = name;
  el.setAttribute('aria-hidden', 'true');
  if (paths[name]) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('d', paths[name]);
    svg.append(path);
    el.append(svg);
  }
  return el;
}
for (const el of document.querySelectorAll('i[data-icon]'))
  el.replaceWith(icon(el.dataset.icon));

function element(tag, className, value) {
  const el = document.createElement(tag);
  if (className) el.className = className;
  if (value !== undefined) el.textContent = value;
  return el;
}

function button(label, style, action, symbol, iconOnly = false) {
  const el = element('button', style);
  el.type = 'button';
  if (symbol) el.append(icon(symbol));
  if (!iconOnly) el.append(document.createTextNode(label));
  else {
    el.title = label;
    el.setAttribute('aria-label', label);
  }
  el.onclick = action;
  return el;
}

function tile(symbol, large = false) {
  const el = element('span', large ? 'tile-icon medium' : 'tile-icon');
  el.append(icon(symbol));
  return el;
}

const main = document.querySelector('#main');
const dialog = document.querySelector('#dialog');
const dialogContent = document.querySelector('#dialog-content');
const selector = document.querySelector('#phone-select');
const secret =
  location.hash.slice(1) || sessionStorage.getItem('relay-session') || '';
if (location.hash) {
  sessionStorage.setItem('relay-session', secret);
  history.replaceState(null, '', location.pathname);
}
const state = { phones: [], addresses: [], port: 0, name: '' };
const titles = {
  overview: 'Overview',
  gallery: 'Gallery',
  files: 'Files',
  apps: 'Apps',
  messages: 'Messages',
  calls: 'Calls',
  contacts: 'Contacts',
};
const descriptions = {
  gallery:
    'Browse photos and videos on the phone and save them to Windows Pictures.',
  files: 'Browse and manage phone storage, or send files to Android.',
  apps: 'Export installed Android app packages or send a package to install on the phone.',
  messages: 'Read, send, and reply to SMS using your phone.',
  calls: 'View recent incoming, outgoing and missed calls.',
  contacts: 'View and edit your phone contacts in one place.',
};
const routeActions = {
  gallery: 'gallery',
  files: 'files',
  apps: 'apps',
  messages: 'sms',
  calls: 'calls',
  contacts: 'contacts',
};
const destinations = new Map();
const transfers = [];
const urls = new Set();
let selected = '';
let view = 'overview';
let renderVersion = 0;
let page = 0;
let filter = '';
let galleryType = '';
let galleryFormat = '';
const galleryBusy = new Set();
const galleryDeletionResults = new Map();
let fileMode = 'browse';
let fileTrail = [];
const galleryPicks = new Map();
let activityPanel;
let ended = false;
let stateTimer;

function phone() {
  return state.phones.find((item) => item.id === selected);
}

async function api(path, options = {}, payload = 'json') {
  const response = await fetch('/api/' + path, {
    ...options,
    headers: { 'X-MyPhoneLink-Session': secret, ...options.headers },
  });
  if (!response.ok) {
    const data = await response.json().catch(() => ({}));
    throw new Error(
      data.error || 'MyPhoneLink could not complete this request.',
    );
  }
  if (response.status === 204) return null;
  return payload === 'blob' ? response.blob() : response.json();
}
const post = (body) => ({
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});
const phonePath = (id, path) =>
  'phone/' + encodeURIComponent(id) + (path ? '/' + path : '');
const action = (id, name, args = {}, payload = 'json') =>
  api(phonePath(id, 'action'), post({ action: name, args }), payload);

function toast(message, error = false) {
  const card = element('div', error ? 'toast error' : 'toast', message);
  document.querySelector('#toasts').append(card);
  setTimeout(() => card.remove(), error ? 8500 : 5200);
}

function blank(title, body, symbol, control) {
  const node = element('div', 'blank');
  node.append(
    tile(symbol, true),
    element('h3', '', title),
    element('p', '', body),
  );
  if (control) node.append(control);
  return node;
}

function panel(title, details, control) {
  const node = element('section', 'panel');
  const header = element('div', 'panel-head');
  const copy = element('div');
  copy.append(element('h2', '', title));
  if (details) copy.append(element('p', '', details));
  header.append(copy);
  if (control) header.append(control);
  node.append(header);
  return node;
}

function openDialog(title, details) {
  dialogContent.replaceChildren(element('h2', '', title));
  if (details) dialogContent.append(element('p', '', details));
  if (!dialog.open) dialog.showModal();
  return dialogContent;
}

function confirm(title, details, label, critical, perform) {
  const content = openDialog(title, details);
  const actions = element('div', 'dialog-actions');
  actions.append(
    button('Cancel', 'secondary', () => dialog.close()),
    button(label, critical ? 'danger' : 'primary', async () => {
      dialog.close();
      try {
        await perform();
      } catch (e) {
        toast(e.message, true);
      }
    }),
  );
  content.append(actions);
}

function clearPairing() {
  if (stateTimer) clearTimeout(stateTimer);
  stateTimer = undefined;
}
dialog.addEventListener('close', clearPairing);

function pairDialog() {
  const content = openDialog(
    'Link an Android phone',
    'Connect both devices to the same Wi-Fi. Open MyPhoneLink on Android, tap Link a PC, then scan this code.',
  );
  if (!state.addresses.length) {
    content.append(
      element(
        'p',
        '',
        'No private Wi-Fi address is available. Connect the PC to a local Wi-Fi network and reopen this dialog.',
      ),
    );
    return;
  }
  const host = document.createElement('select');
  host.setAttribute('aria-label', 'PC Wi-Fi address');
  for (const address of state.addresses) {
    const adapter = state.adapters?.[address];
    const endpoint = address + ':' + state.port;
    host.add(
      new Option(adapter ? adapter + ' · ' + endpoint : endpoint, address),
    );
  }
  const codeArea = element('div');
  content.append(host, codeArea);
  const generate = async () => {
    clearPairing();
    codeArea.replaceChildren(element('p', '', 'Creating pairing code…'));
    try {
      const result = await api('pair', post({ host: host.value }));
      if (!dialog.open || !codeArea.isConnected) return;
      const code = document.createElement('textarea');
      code.readOnly = true;
      code.value = result.value;
      code.setAttribute('aria-label', 'Pairing code');
      const qr = element('img', 'pair-qr');
      qr.alt = 'Scan to pair this PC';
      qr.src = result.qr;
      const copy = button('Copy pairing code', 'primary', async () => {
        try {
          await navigator.clipboard.writeText(code.value);
          toast('Pairing code copied');
        } catch {
          code.select();
          toast('Select and copy the pairing code');
        }
      });
      codeArea.replaceChildren(
        qr,
        element(
          'p',
          '',
          'Use the text code if you prefer to paste it into MyPhoneLink on Android.',
        ),
        code,
        copy,
      );
      stateTimer = setTimeout(() => {
        if (codeArea.isConnected)
          codeArea.replaceChildren(
            element('p', '', 'This pairing code expired.'),
            button('Generate a new code', 'primary', generate, 'refresh'),
          );
      }, 300000);
    } catch (e) {
      codeArea.replaceChildren(element('p', 'failed', e.message));
    }
  };
  host.onchange = generate;
  generate();
}

async function refreshState() {
  if (ended) return;
  const previous = JSON.stringify({ phones: state.phones, selected });
  try {
    const data = await api('state');
    Object.assign(state, data);
    state.phones.sort(
      (a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id),
    );
    if (!phone())
      selected =
        (state.phones.find((item) => item.online) || state.phones[0] || {})
          .id || '';
    selector.replaceChildren();
    if (state.phones.length) {
      for (const device of state.phones)
        selector.add(
          new Option(device.name, device.id, false, device.id === selected),
        );
    } else selector.add(new Option('No linked phone', ''));
    selector.disabled = !state.phones.length;
    document.querySelector('#network-address').textContent = state.addresses
      .length
      ? state.addresses[0]
      : 'No private IPv4';
    if (previous !== JSON.stringify({ phones: state.phones, selected })) {
      if (
        dialog.open &&
        dialogContent.querySelector('.pair-qr') &&
        state.phones.some((p) => p.online)
      ) {
        const old = JSON.parse(previous).phones;
        if (
          state.phones.some(
            (p) =>
              p.online && !old.some((item) => item.id === p.id && item.online),
          )
        )
          dialog.close();
      }
      render();
    }
  } catch (e) {
    if (!state.phones.length) {
      document.querySelector('#network-address').textContent =
        'Session unavailable';
      main.replaceChildren(
        blank('Open MyPhoneLink to reconnect', e.message, 'wifi'),
      );
    }
  }
}

function navigate(next) {
  view = next;
  page = 0;
  filter = '';
  fileTrail = [];
  render();
}

function render() {
  const version = ++renderVersion;
  for (const url of urls) URL.revokeObjectURL(url);
  urls.clear();
  activityPanel = null;
  document.querySelector('#location').textContent = titles[view];
  for (const nav of document.querySelectorAll('[data-view]')) {
    const current = nav.dataset.view === view;
    nav.classList.toggle('active', current);
    if (current) nav.setAttribute('aria-current', 'page');
    else nav.removeAttribute('aria-current');
  }
  main.replaceChildren();
  if (view === 'overview') {
    overview();
    return;
  }
  const heading = element('div', 'section-head');
  const headingCopy = element('div');
  headingCopy.append(
    element('h1', '', titles[view]),
    element('p', 'section-description', descriptions[view]),
  );
  const toolbar = element('div', 'toolbar');
  heading.append(headingCopy, toolbar);
  main.append(heading);
  if (!phone()?.online) {
    const unavailable = element('section', 'panel');
    unavailable.append(
      phone()
        ? blank(
            'Phone is offline',
            'Open MyPhoneLink on your Android phone while it is on the same Wi-Fi as this PC.',
            'phone',
          )
        : blank(
            'Link a phone to continue',
            'Add your Android phone to get started.',
            'phone',
            button('Add device', 'primary', pairDialog, 'plus'),
          ),
    );
    main.append(unavailable);
    renderTransfers();
    return;
  }
  const current = phone();
  if (view === 'contacts') {
    const search = element('input');
    search.type = 'search';
    search.value = filter;
    search.placeholder = 'Search contacts';
    search.setAttribute('aria-label', 'Search contacts');
    const form = element('form', 'toolbar');
    form.append(
      search,
      button('Search', 'secondary', () => form.requestSubmit()),
    );
    form.onsubmit = (event) => {
      event.preventDefault();
      filter = search.value;
      page = 0;
      render();
    };
    toolbar.append(form);
  }
  if (view === 'gallery') toolbar.append(galleryFilters());
  if (view === 'messages')
    toolbar.append(
      button('New SMS', 'primary', () => composeSMS(current), 'plus'),
    );
  if (view === 'files') {
    toolbar.append(
      button(
        fileMode === 'browse' ? 'Shared files' : 'Browse phone',
        'secondary',
        () => {
          fileMode = fileMode === 'browse' ? 'shared' : 'browse';
          fileTrail = [];
          page = 0;
          render();
        },
        'files',
      ),
    );
  }
  toolbar.append(button('Refresh', 'secondary', render, 'refresh', true));
  if (view === 'files' || view === 'gallery' || view === 'apps')
    main.append(uploadPanel(current, view));
  const list = panel(
    view === 'files'
      ? fileMode === 'browse'
        ? 'Phone storage'
        : 'Shared by this phone'
      : view === 'apps'
        ? 'Installed apps'
        : view === 'gallery'
          ? 'Phone gallery'
          : titles[view],
  );
  list.append(
    blank(
      'Loading…',
      'Keep MyPhoneLink open on your phone.',
      routeActions[view] === 'sms' ? 'messages' : view,
    ),
  );
  main.append(list);
  renderTransfers();
  loadList(list, current, version);
}

function overview() {
  const hero = element('section', 'hero');
  const copy = element('div', 'hero-content');
  const activePhone = phone();
  copy.append(
    element(
      'h1',
      '',
      activePhone?.online
        ? 'Connected to ' + activePhone.name
        : 'Link your Android phone',
    ),
    element(
      'p',
      '',
      'Keep MyPhoneLink open on both devices to share over local Wi-Fi.',
    ),
  );
  copy.append(
    phone()?.online
      ? button('Send a file', 'primary', () => navigate('files'), 'upload')
      : button('Link a phone', 'primary', pairDialog, 'plus'),
  );
  const art = element('div', 'hero-visual');
  art.setAttribute('aria-hidden', 'true');
  art.append(
    element('div', 'orbit three'),
    element('div', 'orbit'),
    element('div', 'orbit two'),
  );
  const devices = element('div', 'device-illustration');
  const screen = element('div', 'screen-illustration');
  screen.append(element('span'), element('span'));
  devices.append(screen, element('div', 'phone-illustration', '⇄'));
  art.append(devices);
  hero.append(copy, art);
  const grid = element('div', 'overview-grid');
  const linked = panel(
    'Linked devices',
    null,
    button('Add device', 'secondary', pairDialog, 'plus'),
  );
  const rows = element('div', 'device-list');
  if (!state.phones.length)
    rows.append(
      blank(
        'No phones linked yet',
        'Open MyPhoneLink on your Android phone to connect it to this PC.',
        'phone',
      ),
    );
  for (const device of state.phones) {
    const row = element('div', 'device-row');
    const details = element('div', 'content');
    details.append(
      element('strong', '', device.name),
      element(
        'small',
        device.online ? 'indicator online' : 'indicator',
        device.online ? 'Connected' : 'Offline',
      ),
    );
    const actions = element('div', 'row-actions');
    if (device.id !== selected)
      actions.append(
        button('Select', 'secondary', () => {
          selected = device.id;
          selector.value = device.id;
          render();
        }),
      );
    actions.append(
      button(
        'Forget ' + device.name,
        'secondary',
        () =>
          confirm(
            'Forget this phone?',
            device.name + ' will need a new pairing code to reconnect.',
            'Forget phone',
            true,
            async () => {
              await api(phonePath(device.id), { method: 'DELETE' });
              await refreshState();
            },
          ),
        'close',
        true,
      ),
    );
    row.append(tile('phone'), details, actions);
    rows.append(row);
  }
  linked.append(rows);
  const quick = panel('Quick access');
  const list = element('div', 'quicklist');
  for (const [target, label, details] of [
    ['files', 'Transfer files', 'Send or retrieve files over Wi-Fi'],
    ['gallery', 'Open gallery', 'Browse photos and videos'],
    ['contacts', 'View contacts', 'Find a number and call from Android'],
  ]) {
    const go = button('', '', () => navigate(target));
    const words = element('span');
    words.append(element('b', '', label), element('small', '', details));
    const arrow = icon('right');
    arrow.classList.add('forward');
    go.append(tile(target), words, arrow);
    list.append(go);
  }
  quick.append(list);
  grid.append(linked, quick);
  main.append(hero, grid);
  renderTransfers();
}

function uploadPanel(device, mode) {
  const install = mode === 'apps';
  const title = install ? 'Install an Android app' : 'Send to Android';
  const summary = install
    ? 'Choose an APK or a MyPhoneLink APKS archive. Confirm installation on the phone.'
    : '';
  const area = panel(title, summary);
  const input = element('input');
  input.type = 'file';
  input.multiple = !install;
  input.hidden = true;
  if (install) input.accept = '.apk,.apks';
  else if (mode === 'gallery') input.accept = 'image/*,video/*';
  const drop = element('button', 'drop');
  drop.type = 'button';
  drop.append(
    tile('upload', true),
    element(
      'strong',
      '',
      install ? 'Drop an app package here' : 'Drag and drop files here',
    ),
    element('p', '', 'or click to browse'),
  );
  drop.onclick = () => input.click();
  const destination = destinations.get(device.id);
  const upload = (files) => {
    for (const file of files) {
      if (install && !/\.(apk|apks)$/i.test(file.name)) {
        toast('Choose an APK or a MyPhoneLink APKS archive.', true);
        continue;
      }
      if (
        mode === 'gallery' &&
        !/^(image|video)\//.test(file.type) &&
        !/\.(jpe?g|png|webp|heic|heif|gif|avif|bmp|dng|mp4|webm|mkv|mov|3gp|m4v)$/i.test(
          file.name,
        )
      ) {
        toast(file.name + ' is not a supported photo or video.', true);
        continue;
      }
      sendFile(device, file, mode === 'files' ? destination : null, install);
      if (install) break;
    }
  };
  input.onchange = () => {
    upload(input.files);
    input.value = '';
  };
  drop.ondragover = (event) => {
    event.preventDefault();
    drop.classList.add('dragging');
  };
  drop.ondragleave = () => drop.classList.remove('dragging');
  drop.ondrop = (event) => {
    event.preventDefault();
    drop.classList.remove('dragging');
    upload(event.dataTransfer.files);
  };
  area.append(input, drop);
  const flex = element('div', 'destination');
  if (!install) {
    flex.append(
      element(
        'span',
        '',
        'Destination ' +
          (mode === 'gallery'
            ? '· Android DCIM'
            : '· ' +
              (destination?.name || 'Phone defaults (DCIM or Downloads)')),
      ),
    );
    if (mode === 'files')
      flex.append(
        button(
          'Choose folder',
          'secondary',
          () => folderDialog(device),
          'files',
        ),
      );
  }
  area.append(flex);
  area.classList.add('send-panel');
  return area;
}

async function folderDialog(device, parents = []) {
  const content = openDialog(
    'Choose a destination folder',
    'On Android, tap Allow a phone folder in MyPhoneLink to make it available here.',
  );
  try {
    const data = await action(device.id, 'folders', {
      parent: parents.at(-1)?.id || '',
    });
    if (!dialog.open) return;
    if (parents.length)
      content.append(
        button('Back', 'secondary', () =>
          folderDialog(device, parents.slice(0, -1)),
        ),
      );
    for (const folder of data.items || []) {
      const row = element('div', 'folder-row');
      row.append(
        icon('files'),
        element('span', '', folder.name),
        button('Open', 'secondary', () =>
          folderDialog(device, [...parents, folder]),
        ),
        button('Use folder', 'primary', () => {
          destinations.set(device.id, folder);
          dialog.close();
          render();
        }),
      );
      content.append(row);
    }
    if (!data.items?.length)
      content.append(element('p', '', 'No folders found here.'));
    const actions = element('div', 'dialog-actions');
    const current = parents.at(-1);
    if (current)
      actions.append(
        button('Use ' + current.name, 'primary', () => {
          destinations.set(device.id, current);
          dialog.close();
          render();
        }),
      );
    actions.append(
      button('Use phone defaults', 'secondary', () => {
        destinations.delete(device.id);
        dialog.close();
        render();
      }),
    );
    content.append(actions);
  } catch (e) {
    content.append(element('p', 'failed', e.message));
  }
}

function transfer(name, detail, percent = 0) {
  const item = { name, detail, percent, done: false };
  transfers.unshift(item);
  renderTransfers();
  return item;
}

function updateTransfer(item, detail, error = false) {
  item.detail = detail;
  item.done = true;
  item.error = error;
  renderTransfers();
  toast(item.name + '\n' + detail, error);
}

function renderTransfers() {
  if (!transfers.length) return;
  activityPanel?.remove();
  activityPanel = panel(
    'Transfer activity',
    null,
    button('Clear completed', 'secondary', () => {
      for (let i = transfers.length - 1; i >= 0; i--)
        if (transfers[i].done) transfers.splice(i, 1);
      if (transfers.length) renderTransfers();
      else {
        activityPanel.remove();
        activityPanel = null;
      }
    }),
  );
  activityPanel.classList.add('transfer');
  const rows = element('div', 'panel-list');
  for (const item of transfers) {
    const row = element('div', 'device-row');
    const text = element('div', 'content');
    text.append(
      element('strong', '', item.name),
      element('small', item.error ? 'failed' : '', item.detail),
    );
    if (!item.done) {
      const bar = element('progress');
      bar.max = 100;
      if (item.percent > 0 && item.percent < 100) bar.value = item.percent;
      bar.setAttribute('aria-label', 'Transfer progress');
      text.append(bar);
    }
    row.append(tile('files'), text);
    rows.append(row);
  }
  activityPanel.append(rows);
  main.append(activityPanel);
}

const uploadQueue = [];
let uploading = false;

function sendFile(device, file, folder, install) {
  const item = transfer(file.name, 'Waiting to send to ' + device.name);
  uploadQueue.push({ device, file, folder, install, item });
  drainUploads();
}

async function drainUploads() {
  if (uploading) return;
  uploading = true;
  while (uploadQueue.length) {
    const { device, file, folder, install, item } = uploadQueue.shift();
    try {
      const receipt = await new Promise((resolve, reject) => {
        const request = new XMLHttpRequest();
        const query = new URLSearchParams({
          name: file.name,
          mime: file.type,
          folder: folder?.id || '',
          install: String(install),
        });
        request.open(
          'PUT',
          '/api/' + phonePath(device.id, 'upload') + '?' + query,
        );
        request.setRequestHeader('X-MyPhoneLink-Session', secret);
        request.responseType = 'json';
        request.upload.onprogress = (event) => {
          const percent = event.lengthComputable
            ? Math.floor((event.loaded / event.total) * 100)
            : 0;
          if (percent === item.percent) return;
          item.percent = percent;
          item.detail =
            percent >= 100
              ? 'Sending over Wi-Fi to ' + device.name
              : 'Preparing file · ' + percent + '%';
          renderTransfers();
        };
        request.onload = () =>
          request.status >= 200 && request.status < 300
            ? resolve(request.response || {})
            : reject(
                new Error(request.response?.error || 'The transfer failed.'),
              );
        request.onerror = () =>
          reject(new Error('The Windows connection closed.'));
        item.detail = 'Preparing file';
        renderTransfers();
        request.send(file);
      });
      updateTransfer(item, receipt.message || 'Sent');
    } catch (e) {
      updateTransfer(item, e.message, true);
    }
  }
  uploading = false;
}

async function download(device, item, kind) {
  const name = item.filename || item.name || 'download';
  const activity = transfer(name, 'Receiving from ' + device.name);
  try {
    const data = await action(device.id, 'download', {
      id: item.id,
      name,
      kind,
      mime: item.mime || '',
    });
    updateTransfer(activity, 'Saved to ' + data.saved);
    return true;
  } catch (e) {
    updateTransfer(activity, e.message, true);
    return false;
  }
}

function prettyDate(value) {
  return value
    ? new Intl.DateTimeFormat(undefined, {
        dateStyle: 'medium',
        timeStyle: 'short',
      }).format(new Date(value))
    : '';
}

function prettySize(value) {
  if (!Number.isFinite(value) || value < 0) return '';
  if (value < 1024) return value + ' B';
  if (value < 1048576) return (value / 1024).toFixed(1) + ' KB';
  if (value < 1073741824) return (value / 1048576).toFixed(1) + ' MB';
  return (value / 1073741824).toFixed(1) + ' GB';
}

function call(device, item) {
  confirm(
    'Call ' + (item.name || item.number) + '?',
    'MyPhoneLink will place the call to ' +
      item.number +
      ' on ' +
      device.name +
      '.',
    'Start call',
    false,
    async () => {
      const response = await action(device.id, 'call', { number: item.number });
      toast(response.message);
    },
  );
}

function labeledInput(text, input) {
  const label = element('label', 'field-label', text);
  label.append(input);
  return label;
}

function galleryFilters() {
  const form = element('div', 'toolbar');
  const type = document.createElement('select');
  type.setAttribute('aria-label', 'Gallery media type');
  for (const [name, value] of [
    ['Photos and videos', ''],
    ['Photos', 'image'],
    ['Videos', 'video'],
  ])
    type.add(new Option(name, value));
  type.value = galleryType;
  type.onchange = () => {
    galleryType = type.value;
    page = 0;
    render();
  };
  form.append(type);
  if (galleryType !== 'video') {
    const format = document.createElement('select');
    format.setAttribute('aria-label', 'Photo format');
    for (const [name, value] of [
      ['All photo formats', ''],
      ['JPG and RAW', 'jpg-raw'],
      ['JPG only', 'jpg'],
      ['RAW only', 'raw'],
    ])
      format.add(new Option(name, value));
    format.value = galleryFormat;
    format.onchange = () => {
      galleryFormat = format.value;
      page = 0;
      render();
    };
    form.append(format);
  }
  return form;
}

function selectionFor(device) {
  if (!galleryPicks.has(device.id)) galleryPicks.set(device.id, new Map());
  return galleryPicks.get(device.id);
}

function galleryDeletionStatus(device) {
  const status = element('div', 'gallery-deletion-status');
  status.id = 'gallery-deletion-status';
  status.setAttribute('role', 'status');
  repaintGalleryDeletion(status, galleryDeletionResults.get(device.id));
  return status;
}

function repaintGalleryDeletion(status, result) {
  status.replaceChildren();
  status.hidden = !result;
  if (!result) return;
  status.classList.toggle('failed', !!result.failures?.length);
  status.append(element('strong', '', result.message));
  if (result.failures?.length) {
    const details = element('ul');
    for (const failure of result.failures)
      details.append(element('li', '', failure));
    status.append(details);
  }
}

function reportGalleryDeletion(device, result) {
  galleryDeletionResults.set(device.id, result);
  const status = document.querySelector('#gallery-deletion-status');
  if (status && phone()?.id === device.id)
    repaintGalleryDeletion(status, result);
}

function galleryView(container, device, items, version) {
  const selection = selectionFor(device);
  const controls = element('div', 'toolbar selection-tools');
  const count = element('span', 'selection-count');
  const visible = new Map();
  const pickAll = button('Select this page', 'secondary', () => {
    for (const item of items) selection.set(item.id, item);
    reflect();
  });
  const clear = button('Clear', 'secondary', () => {
    selection.clear();
    reflect();
  });
  const save = button(
    'Save selected',
    'primary',
    async () => {
      const chosen = [...selection.values()];
      if (galleryBusy.has(device.id)) return;
      galleryBusy.add(device.id);
      reflect();
      try {
        for (const item of chosen) {
          if (await download(device, item, 'media')) selection.delete(item.id);
          reflect();
        }
      } finally {
        galleryBusy.delete(device.id);
        if (
          view === 'gallery' &&
          phone()?.id === device.id &&
          version !== renderVersion
        )
          render();
        else reflect();
      }
    },
    'download',
  );
  const remove = button(
    'Delete selected',
    'danger',
    () => requestGalleryDeletion(device, [...selection.values()]),
    'trash',
  );
  function reflect() {
    count.textContent = selection.size + ' selected';
    clear.disabled = !selection.size;
    save.disabled = remove.disabled =
      !selection.size || galleryBusy.has(device.id);
    for (const [id, checkbox] of visible) checkbox.checked = selection.has(id);
  }
  controls.append(count, pickAll, clear, save, remove);
  container.append(controls, galleryDeletionStatus(device));
  if (!items.length)
    container.append(
      blank('No matching items', 'Try another media filter.', 'gallery'),
    );
  const thumbs = [];
  const monthFormat = new Intl.DateTimeFormat(undefined, {
    year: 'numeric',
    month: 'long',
  });
  let activeMonth;
  let grid;
  for (const item of items) {
    const month =
      item.date > 0 ? monthFormat.format(new Date(item.date)) : 'Unknown date';
    if (month !== activeMonth) {
      activeMonth = month;
      const group = element('section', 'gallery-group');
      grid = element('div', 'gallery');
      group.append(element('h3', 'gallery-month', month), grid);
      container.append(group);
    }
    const card = element('article', 'media');
    const media = element('div', 'media-image');
    media.append(icon(item.type === 'video' ? 'video' : 'gallery'));
    const checkbox = element('input');
    checkbox.type = 'checkbox';
    checkbox.setAttribute('aria-label', 'Select ' + (item.name || 'photo'));
    checkbox.onchange = () => {
      if (checkbox.checked) selection.set(item.id, item);
      else selection.delete(item.id);
      reflect();
    };
    const pick = element('label', 'media-pick');
    pick.append(checkbox);
    media.append(pick);
    visible.set(item.id, checkbox);
    thumbs.push({ item, media });
    const copy = element('div', 'media-info');
    const name = element('strong', '', item.name || 'Untitled');
    name.title = item.name || 'Untitled';
    const actions = element('div', 'media-actions');
    actions.append(
      button(
        'Save ' + item.name + ' to Pictures',
        'secondary',
        () => download(device, item, 'media'),
        'download',
        true,
      ),
      button(
        'Delete ' + item.name + ' from phone',
        'danger',
        () => requestGalleryDeletion(device, [item]),
        'trash',
        true,
      ),
    );
    const badge =
      item.type === 'video' ? 'Video' : item.format?.toUpperCase() || 'Photo';
    copy.append(
      name,
      element(
        'small',
        '',
        [badge, prettySize(item.size)].filter(Boolean).join(' · '),
      ),
      actions,
    );
    card.append(media, copy);
    grid.append(card);
  }
  pickAll.disabled = !items.length;
  reflect();
  showThumbnails(thumbs, device, version);
}

function requestGalleryDeletion(device, items) {
  if (!items.length || galleryBusy.has(device.id)) return;
  confirm(
    'Delete from the phone?',
    items.length +
      ' gallery item' +
      (items.length === 1 ? '' : 's') +
      ' will be permanently removed from ' +
      device.name +
      '.',
    'Delete from phone',
    true,
    async () => {
      if (galleryBusy.has(device.id)) return;
      galleryBusy.add(device.id);
      const selection = selectionFor(device);
      const names = new Map(items.map((item) => [item.id, item.name]));
      const failures = [];
      let deleted = 0;
      let missing = 0;
      reportGalleryDeletion(device, { message: 'Deleting selected items…' });
      try {
        for (let i = 0; i < items.length; i += 150) {
          const group = items.slice(i, i + 150);
          const response = await action(device.id, 'gallery-delete', {
            ids: JSON.stringify(group.map((item) => item.id)),
          });
          const gone = response.deletedIds || [];
          const absent = response.missingIds || [];
          deleted += gone.length;
          missing += absent.length;
          for (const id of [...gone, ...absent]) selection.delete(id);
          if (response.failures?.length) {
            for (const failure of response.failures)
              failures.push(
                (names.get(failure.id) || 'Gallery item') +
                  ' · ' +
                  failure.message,
              );
          } else if (response.error) {
            failures.push(response.error);
          }
        }
      } catch (e) {
        failures.push(e.message);
      } finally {
        galleryBusy.delete(device.id);
        const summary =
          deleted +
          ' deleted from the phone gallery' +
          (missing ? ' · ' + missing + ' already absent' : '');
        if (failures.length)
          reportGalleryDeletion(device, {
            message: summary + ' · Some items need attention',
            failures,
          });
        else {
          reportGalleryDeletion(device, { message: summary });
          toast(summary);
        }
        if (
          (deleted || missing) &&
          view === 'gallery' &&
          phone()?.id === device.id
        ) {
          page = 0;
          render();
        }
      }
    },
  );
}

function openFileFolder(trail) {
  fileTrail = trail;
  page = 0;
  render();
}

function fileBreadcrumbs() {
  const path = element('nav', 'file-path toolbar');
  path.setAttribute('aria-label', 'Phone folder path');
  path.append(button('Storage', 'secondary', () => openFileFolder([])));
  for (const [index, folder] of fileTrail.entries()) {
    path.append(
      icon('right'),
      button(folder.name, 'secondary', () =>
        openFileFolder(fileTrail.slice(0, index + 1)),
      ),
    );
  }
  return path;
}

function renameFile(device, item) {
  const content = openDialog('Rename file on phone');
  const form = element('form', 'edit-form');
  const input = element('input');
  input.value = item.name;
  input.required = true;
  input.maxLength = 255;
  form.append(labeledInput('Filename', input));
  addDialogSubmit(form, 'Rename', async () => {
    const response = await action(device.id, 'file-rename', {
      id: item.id,
      name: input.value,
    });
    toast(response.message);
    render();
  });
  content.append(form);
  input.focus();
  input.select();
}

function addDialogSubmit(form, label, submit) {
  const error = element('p', 'failed');
  error.setAttribute('role', 'alert');
  const actions = element('div', 'dialog-actions');
  const save = element('button', 'primary', label);
  save.type = 'submit';
  actions.append(
    button('Cancel', 'secondary', () => dialog.close()),
    save,
  );
  form.append(error, actions);
  form.onsubmit = async (event) => {
    event.preventDefault();
    if (save.disabled) return;
    save.disabled = true;
    error.textContent = '';
    try {
      await submit();
      dialog.close();
    } catch (e) {
      error.textContent = e.message;
    } finally {
      save.disabled = false;
    }
  };
}

function smsContactPicker(device, to, body) {
  const picker = element('section', 'sms-contact-picker');
  const search = element('input');
  search.type = 'search';
  search.placeholder = 'Search contacts';
  search.setAttribute('aria-label', 'Find a contact for SMS');
  const results = element('div', 'sms-contact-results');
  results.setAttribute('aria-live', 'polite');
  const navigation = element('div', 'toolbar');
  let offset = 0;
  let request = 0;
  let debounce;
  const previous = button('Previous contacts', 'secondary', () =>
    load(Math.max(0, offset - 60)),
  );
  const next = button('More contacts', 'secondary', () => load(offset + 60));
  navigation.append(previous, next);
  function close() {
    picker.hidden = true;
    request++;
  }
  async function load(start = 0) {
    const searchRequest = ++request;
    previous.disabled = next.disabled = true;
    results.replaceChildren(element('p', '', 'Loading contacts…'));
    try {
      const data = await action(device.id, 'contacts', {
        query: search.value.trim(),
        offset: String(start),
      });
      if (searchRequest !== request || !picker.isConnected || picker.hidden)
        return;
      offset = start;
      results.replaceChildren();
      for (const contact of data.items || []) {
        const numbers = (contact.fields || []).filter(
          (field) =>
            field.type === 'vnd.android.cursor.item/phone_v2' && field.value,
        );
        if (!numbers.length && contact.number)
          numbers.push({ value: contact.number });
        for (const number of numbers) {
          const label = [contact.name || 'Contact', number.tag, number.value]
            .filter(Boolean)
            .join(' · ');
          results.append(
            button(label, 'secondary sms-contact-result', () => {
              to.value = number.value;
              close();
              body.focus();
            }),
          );
        }
      }
      if (!results.childElementCount)
        results.append(element('p', '', 'No phone numbers on this page.'));
      previous.disabled = start === 0;
      next.disabled = data.next === null || data.next === undefined;
    } catch (e) {
      if (searchRequest === request && !picker.hidden)
        results.replaceChildren(element('p', 'failed', e.message));
    }
  }
  search.oninput = () => {
    clearTimeout(debounce);
    request++;
    debounce = setTimeout(() => {
      if (!picker.hidden) load();
    }, 220);
  };
  search.onkeydown = (event) => {
    if (event.key !== 'Enter') return;
    event.preventDefault();
    clearTimeout(debounce);
    load();
  };
  picker.append(search, results, navigation);
  close();
  const choose = button(
    'Choose contact',
    'secondary',
    () => {
      if (!picker.hidden) {
        close();
        return;
      }
      picker.hidden = false;
      search.focus();
      load();
    },
    'contacts',
  );
  return [choose, picker];
}

function composeSMS(device, number = '') {
  const content = openDialog(
    number ? 'Send SMS to ' + number : 'New SMS',
    'The SMS will be sent from ' + device.name + '.',
  );
  const form = element('form', 'edit-form');
  const to = element('input');
  to.type = 'tel';
  to.value = number;
  to.required = true;
  to.maxLength = 45;
  const body = element('textarea');
  body.rows = 5;
  body.required = true;
  body.maxLength = 2000;
  form.append(
    labeledInput('Phone number', to),
    ...smsContactPicker(device, to, body),
    labeledInput('Message', body),
  );
  addDialogSubmit(form, 'Send SMS', async () => {
    const response = await action(device.id, 'sms-send', {
      number: to.value.trim(),
      body: body.value,
    });
    toast(response.message);
    if (view === 'messages') {
      page = 0;
      render();
    }
  });
  content.append(form);
  (number ? body : to).focus();
}

const contactAddTypes = [
  ['Phone', 'vnd.android.cursor.item/phone_v2'],
  ['Email', 'vnd.android.cursor.item/email_v2'],
  ['Address', 'vnd.android.cursor.item/postal-address_v2'],
];

function editContact(device, item) {
  const content = openDialog('Edit ' + (item.name || 'contact'));
  const form = element('form', 'edit-form');
  const fields = element('div', 'edit-fields');
  const editors = [];
  function addField(field) {
    const input =
      field.label === 'Note' || field.label === 'Address'
        ? element('textarea')
        : element('input');
    input.value = field.value || '';
    input.maxLength = 5000;
    input.readOnly = !!field.readOnly;
    const label = [field.label, field.tag].filter(Boolean).join(' · ');
    fields.append(labeledInput(label, input));
    let extra;
    if (field.extra !== undefined) {
      extra = element('input');
      extra.value = field.extra;
      extra.maxLength = 1000;
      extra.readOnly = !!field.readOnly;
      fields.append(labeledInput('Job title', extra));
    }
    editors.push({ field, input, extra });
    return input;
  }
  for (const field of item.fields || []) addField(field);
  const add = element('div', 'toolbar');
  const kind = document.createElement('select');
  kind.setAttribute('aria-label', 'Field to add');
  for (const [label, value] of contactAddTypes)
    kind.add(new Option(label, value));
  add.append(
    kind,
    button(
      'Add field',
      'secondary',
      () =>
        addField({
          type: kind.value,
          label: kind.selectedOptions[0].text,
          value: '',
        }).focus(),
      'plus',
    ),
  );
  form.append(fields, add);
  addDialogSubmit(form, 'Save contact', async () => {
    const changes = editors
      .filter(
        ({ field, input, extra }) =>
          !field.readOnly &&
          (field.id
            ? input.value !== field.value ||
              (extra && extra.value !== field.extra)
            : input.value.trim()),
      )
      .map(({ field, input, extra }) => ({
        id: field.id || '',
        type: field.type,
        value: input.value,
        extra: extra?.value || '',
      }));
    if (!changes.length) return;
    const response = await action(device.id, 'contact-save', {
      id: item.id,
      lookup: item.lookup,
      changes: JSON.stringify(changes),
    });
    toast(response.message);
    if (view === 'contacts') render();
  });
  content.append(form);
}

function contactCard(device, contact) {
  const card = element('li', 'list-item contact-item');
  const body = element('div');
  const name = contact.name || 'Unnamed contact';
  body.append(element('strong', '', name));
  const details = element('div', 'contact-fields');
  const fields =
    contact.fields ||
    (contact.number
      ? [{ label: 'Phone', value: contact.number, type: contactAddTypes[0][1] }]
      : []);
  for (const field of fields) {
    if (
      (!field.value && !field.extra) ||
      (field.label === 'Name' && field.value === name)
    )
      continue;
    const fieldRow = element('div', 'contact-field');
    const text = element('div');
    text.append(
      element(
        'small',
        '',
        [field.label, field.tag].filter(Boolean).join(' · '),
      ),
      element('p', '', [field.value, field.extra].filter(Boolean).join(' · ')),
    );
    const actions = element('div', 'row-actions');
    if (field.type === contactAddTypes[0][1] && field.value) {
      actions.append(
        button(
          'Call',
          'secondary',
          () => call(device, { name, number: field.value }),
          'call',
        ),
        button(
          'SMS',
          'secondary',
          () => composeSMS(device, field.value),
          'messages',
        ),
      );
    }
    fieldRow.append(text, actions);
    details.append(fieldRow);
  }
  body.append(details);
  const controls = element('div', 'row-actions');
  if (contact.lookup)
    controls.append(
      button('Edit', 'secondary', () => editContact(device, contact)),
    );
  card.append(tile('contacts'), body, controls);
  return card;
}

function standardItem(currentView, device, item, browsing) {
  if (currentView === 'contacts') return contactCard(device, item);
  const row = element('li', 'list-item');
  const content = element('div');
  const context = [
    item.type,
    item.number && item.name ? item.number : '',
    prettyDate(item.date),
    prettySize(item.size),
    item.duration
      ? Math.floor(item.duration / 60) + 'm ' + (item.duration % 60) + 's'
      : '',
  ]
    .filter(Boolean)
    .join(' · ');
  content.append(element('strong', '', item.name || item.number || 'Unknown'));
  if (context) content.append(element('small', '', context));
  if (item.body) content.append(element('p', '', item.body));
  const controls = element('div', 'row-actions');
  if (browsing && item.folder) {
    controls.append(
      button(
        'Open',
        'secondary',
        () => openFileFolder([...fileTrail, item]),
        'right',
      ),
    );
  } else if (currentView === 'files' || currentView === 'apps') {
    const kind = currentView === 'apps' ? 'app' : browsing ? 'storage' : 'file';
    controls.append(
      button(
        kind === 'app' ? 'Export' : 'Download',
        'secondary',
        () => download(device, item, kind),
        'download',
      ),
    );
    if (browsing) {
      controls.append(
        button('Rename', 'secondary', () => renameFile(device, item)),
        button(
          'Delete ' + item.name,
          'danger',
          () =>
            confirm(
              'Delete file from phone?',
              item.name + ' will be permanently removed.',
              'Delete file',
              true,
              async () => {
                const response = await action(device.id, 'file-delete', {
                  id: item.id,
                });
                toast(response.message);
                render();
              },
            ),
          'trash',
          true,
        ),
      );
    }
  }
  if (currentView === 'calls' && item.number)
    controls.append(
      button('Call', 'secondary', () => call(device, item), 'call'),
    );
  if (
    currentView === 'messages' &&
    item.name &&
    /^\+?[0-9(). -]{1,45}$/.test(item.name)
  )
    controls.append(
      button(
        'Reply',
        'secondary',
        () => composeSMS(device, item.name),
        'messages',
      ),
    );
  row.append(tile(currentView), content, controls);
  return row;
}

async function loadList(container, device, version) {
  const currentView = view;
  const browsing = currentView === 'files' && fileMode === 'browse';
  const request = browsing ? 'file-browse' : routeActions[currentView];
  let data;
  try {
    data = await action(device.id, request, {
      offset: String(page),
      query: filter,
      kind: galleryType,
      format: galleryFormat,
      parent: browsing ? fileTrail.at(-1)?.id || '' : '',
    });
  } catch (e) {
    if (version !== renderVersion) return;
    container.lastChild.remove();
    if (browsing) container.append(fileBreadcrumbs());
    container.append(
      blank(
        'Could not load ' + titles[currentView].toLowerCase(),
        e.message,
        'unlock',
        button('Retry', 'secondary', render, 'refresh'),
      ),
    );
    return;
  }
  if (version !== renderVersion) return;
  container.lastChild.remove();
  const items = data.items || [];
  if (currentView === 'gallery') {
    galleryView(container, device, items, version);
  } else {
    if (browsing) container.append(fileBreadcrumbs());
    if (!items.length) {
      const hint =
        currentView === 'files' && !browsing
          ? 'On Android, tap Share files with linked PCs to choose documents.'
          : 'This view has no items.';
      container.append(blank('No items to show', hint, currentView));
    } else {
      const list = element('ul', 'content-list');
      for (const item of items)
        list.append(standardItem(currentView, device, item, browsing));
      container.append(list);
    }
  }
  if (page || (data.next !== null && data.next !== undefined)) {
    const pager = element('div', 'pager panel-list');
    const back = button('Previous', 'secondary', () => {
      page = Math.max(0, page - 60);
      render();
    });
    const forward = button('Next', 'secondary', () => {
      page = data.next;
      render();
    });
    back.disabled = page === 0;
    forward.disabled = data.next === null || data.next === undefined;
    pager.append(
      back,
      element(
        'span',
        '',
        items.length ? page + 1 + '–' + (page + items.length) : String(page),
      ),
      forward,
    );
    container.append(pager);
  }
}

function showThumbnails(thumbs, device, version) {
  const queue = [];
  let active = 0;
  const observer = new IntersectionObserver(
    (entries) => {
      for (const entry of entries)
        if (entry.isIntersecting) {
          observer.unobserve(entry.target);
          const thumb = thumbs.find((item) => item.media === entry.target);
          if (thumb) queue.push(thumb);
        }
      load();
    },
    { rootMargin: '85px' },
  );
  function load() {
    while (active < 2 && queue.length && version === renderVersion) {
      const { item, media } = queue.shift();
      active++;
      action(device.id, 'thumb', { id: item.id }, 'blob')
        .then((blob) => {
          if (version !== renderVersion) return;
          const img = element('img');
          img.alt = '';
          img.src = URL.createObjectURL(blob);
          urls.add(img.src);
          media.append(img);
        })
        .catch(() => {})
        .finally(() => {
          active--;
          load();
        });
    }
    if (version !== renderVersion) observer.disconnect();
  }
  for (const thumb of thumbs) observer.observe(thumb.media);
}

for (const nav of document.querySelectorAll('[data-view]'))
  nav.onclick = () => navigate(nav.dataset.view);
selector.onchange = () => {
  selected = selector.value;
  page = 0;
  fileTrail = [];
  render();
};
document.querySelector('#add-device').onclick = pairDialog;
document.querySelector('#quit').onclick = () =>
  confirm(
    'Quit MyPhoneLink?',
    'Phones will disconnect from this PC.',
    'Quit MyPhoneLink',
    false,
    async () => {
      await api('quit', { method: 'POST' });
      ended = true;
      main.replaceChildren(
        blank('MyPhoneLink is closed', 'You can close this window.', 'power'),
      );
      window.close();
    },
  );
render();
refreshState();
setInterval(refreshState, 4000);
