/* RedGreen UI — Theme Engine, Accessible Interactions & Project Flows */

(() => {
  'use strict';

  const THEME_STORAGE_KEY = 'rg.theme';

  /* ---------------------------------------------------------------------- */
  /* 1. Extensible Switchable Theme Engine                                  */
  /* ---------------------------------------------------------------------- */
  const root = document.documentElement;
  const allowedThemes = (root.dataset.rgThemes || 'snow')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  const defaultTheme = allowedThemes[0] || 'snow';

  function syncThemeControls(themeId) {
    document.querySelectorAll('[data-theme-select]').forEach((select) => {
      if (select.value !== themeId) select.value = themeId;
    });
  }

  function applyTheme(themeId, persist = true) {
    const resolved = allowedThemes.includes(themeId) ? themeId : defaultTheme;
    root.dataset.theme = resolved;
    syncThemeControls(resolved);
    if (persist) {
      try {
        localStorage.setItem(THEME_STORAGE_KEY, resolved);
      } catch {
        // Ignore storage errors (private mode / quota)
      }
    }
    window.dispatchEvent(new CustomEvent('rg:theme-change', { detail: { theme: resolved } }));
  }

  window.RedGreenTheme = {
    list: () => [...allowedThemes],
    get: () => root.dataset.theme || defaultTheme,
    set: (themeId) => applyTheme(themeId, true),
  };

  syncThemeControls(window.RedGreenTheme.get());

  document.addEventListener('change', (event) => {
    const select = event.target.closest?.('[data-theme-select]');
    if (!select) return;
    applyTheme(select.value, true);
  });

  window.addEventListener('storage', (event) => {
    if (event.key === THEME_STORAGE_KEY && event.newValue) {
      applyTheme(event.newValue, false);
    }
  });

  /* ---------------------------------------------------------------------- */
  /* 2. Responsive Navbar Measurement (no hard-coded breakpoint)            */
  /* ---------------------------------------------------------------------- */
  const header = document.querySelector('.site-header');
  if (header) {
    const inner = header.querySelector('.header-inner');
    const menu = header.querySelector('#site-menu');
    let lastHeaderWidth = 0;

    const measure = () => {
      if (!inner || !menu) return;
      const wasWide = header.classList.contains('is-wide');
      const currentWidth = header.clientWidth;
      if (!wasWide && currentWidth <= lastHeaderWidth && lastHeaderWidth > 0) {
        return;
      }
      lastHeaderWidth = currentWidth;
      const wasOpen = menu.matches?.(':popover-open') ?? false;

      header.classList.add('is-measuring');
      header.classList.add('is-wide');
      menu.removeAttribute('popover');

      const fits = inner.scrollWidth <= inner.clientWidth + 1;
      if (!fits) {
        header.classList.remove('is-wide');
        menu.setAttribute('popover', 'auto');
        if (wasOpen && typeof menu.showPopover === 'function') {
          try {
            menu.showPopover();
          } catch {
            // Ignore if already open
          }
        }
      }
      requestAnimationFrame(() => header.classList.remove('is-measuring'));
    };

    measure();
    if ('ResizeObserver' in window) {
      const ro = new ResizeObserver(() => measure());
      ro.observe(header);
      if (menu) ro.observe(menu);
    } else {
      window.addEventListener('resize', measure);
    }
  }

  /* ---------------------------------------------------------------------- */
  /* 3. Dialog light-dismiss fallback (Safari lacks closedby)               */
  /* ---------------------------------------------------------------------- */
  if (!('closedBy' in HTMLDialogElement.prototype)) {
    const outside = (e, dialog) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    document.querySelectorAll('dialog[closedby="any"]').forEach((dialog) => {
      let pressedOutside = false;
      dialog.addEventListener('pointerdown', (e) => {
        pressedOutside = outside(e, dialog);
      });
      dialog.addEventListener('pointerup', (e) => {
        if (pressedOutside && outside(e, dialog)) dialog.close();
      });
    });
  }

  /* ---------------------------------------------------------------------- */
  /* 4. Copy Button (Invoker Commands + click fallback + VoiceOver dedup)   */
  /* ---------------------------------------------------------------------- */
  const copyTimers = new WeakMap();
  let lastCopyMessage = '';

  function legacyCopy(text) {
    const prevFocus = document.activeElement;
    const field = Object.assign(document.createElement('textarea'), { value: text });
    field.setAttribute('readonly', '');
    field.style.cssText = 'position:fixed;inset-block-start:0;opacity:0';
    document.body.append(field);
    field.select();
    try {
      return document.execCommand('copy');
    } finally {
      field.remove();
      prevFocus?.focus({ preventScroll: true });
    }
  }

  function reportCopy(button, ok) {
    const tip = button.nextElementSibling;
    clearTimeout(copyTimers.get(button));
    button.removeAttribute('data-copied');
    button.removeAttribute('data-failed');
    let message = ok ? 'Copied' : 'Copy failed';
    if (message === lastCopyMessage) message += '\u00A0';
    lastCopyMessage = message;

    if (tip) tip.textContent = '';
    void button.offsetWidth;
    button.setAttribute(ok ? 'data-copied' : 'data-failed', '');
    if (tip) requestAnimationFrame(() => (tip.textContent = message));

    copyTimers.set(
      button,
      setTimeout(() => {
        button.removeAttribute('data-copied');
        button.removeAttribute('data-failed');
        if (tip) tip.textContent = '';
      }, 2000)
    );
  }

  async function copyTarget(button, target) {
    const text = target.matches('input, textarea')
      ? target.value
      : (target.innerText || target.textContent || '').trim();
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      reportCopy(button, true);
    } catch {
      reportCopy(button, legacyCopy(text));
    }
  }

  if ('CommandEvent' in window) {
    document.addEventListener(
      'command',
      (event) => {
        if (event.command === '--copy' && event.target) {
          copyTarget(event.source, event.target);
        }
      },
      true
    );
  } else {
    document.addEventListener('click', (event) => {
      if (event.defaultPrevented) return;
      const button = event.target.closest?.('button[command="--copy"]');
      if (!button) return;
      const target = document.getElementById(button.getAttribute('commandfor'));
      if (target) copyTarget(button, target);
    });
  }

  /* ---------------------------------------------------------------------- */
  /* 5. Consistent ARIA sync for :user-invalid                              */
  /* ---------------------------------------------------------------------- */
  const announcer = document.getElementById('rg-announcer');
  const flagged = new WeakSet();
  const announced = new WeakSet();
  let announceTimer;

  const linkError = (el, shown) => {
    const errorId = el.dataset.error;
    if (!errorId) return;
    const ids = (el.getAttribute('aria-describedby') || '')
      .split(/\s+/)
      .filter((id) => id && id !== errorId);
    if (shown) ids.push(errorId);
    if (ids.length) el.setAttribute('aria-describedby', ids.join(' '));
    else el.removeAttribute('aria-describedby');
  };

  const syncAria = (el, shouldAnnounce = false) => {
    if (!el?.matches?.('input, select, textarea')) return;
    let invalid = false;
    try {
      invalid = el.matches(':user-invalid');
    } catch {
      invalid = false;
    }
    if (invalid) {
      if (shouldAnnounce && announcer && !announced.has(el)) {
        const errorEl = document.getElementById(el.dataset.error);
        if (errorEl) {
          clearTimeout(announceTimer);
          announcer.textContent = '';
          announceTimer = setTimeout(() => {
            announcer.textContent = errorEl.textContent.trim();
          }, 300);
          announced.add(el);
        }
      }
      el.setAttribute('aria-invalid', 'true');
      linkError(el, true);
      flagged.add(el);
    } else if (flagged.has(el) || el.getAttribute('aria-invalid') !== 'true') {
      el.setAttribute('aria-invalid', 'false');
      linkError(el, false);
      flagged.delete(el);
      announced.delete(el);
    }
  };

  document.querySelectorAll('input, select, textarea').forEach((el) => syncAria(el));
  document.addEventListener('blur', (e) => syncAria(e.target, true), true);
  document.addEventListener('input', (e) => {
    if (e.target.hasAttribute?.('aria-invalid')) syncAria(e.target);
  });
  document.addEventListener('change', (e) => syncAria(e.target, true), true);
  document.addEventListener(
    'invalid',
    (e) => {
      announced.add(e.target);
      syncAria(e.target);
    },
    true
  );

  /* ---------------------------------------------------------------------- */
  /* 6. Shared helpers                                                      */
  /* ---------------------------------------------------------------------- */
  function showBanner(el, message, type = 'danger') {
    if (!el) return;
    el.className = `alert alert-${type}`;
    el.replaceChildren();
    const span = document.createElement('span');
    span.textContent = message;
    el.append(span);
    el.hidden = false;
  }

  function showReauthBanner(el) {
    if (!el) return;
    el.className = 'alert alert-warn';
    el.replaceChildren();
    const span = document.createElement('span');
    span.textContent = 'Your GitHub session has expired. Please sign in again to continue.';
    const link = document.createElement('a');
    link.href = '/api/v1/auth/github/login';
    link.className = 'btn btn-secondary btn-sm';
    link.textContent = 'Sign in again';
    el.append(span, link);
    el.hidden = false;
  }

  function hideBanner(el) {
    if (!el) return;
    el.hidden = true;
    el.replaceChildren();
  }

  async function readErrorJson(response) {
    try {
      return await response.json();
    } catch {
      return { error: 'Something went wrong. Please try again.' };
    }
  }

  function buildTelemetrySnippet(apiKeyOrPlaceholder) {
    return [
      `# Errors`,
      `curl -X POST ${window.location.origin}/api/v1/errors \\`,
      `  -H "X-RedGreen-Key: ${apiKeyOrPlaceholder}" \\`,
      `  -H "Content-Type: application/json" \\`,
      `  -d '{"stack_trace":"..."}'`,
      ``,
      `# OpenObserve logs (OTLP via RedGreen proxy)`,
      `OTEL_EXPORTER_OTLP_HEADERS="X-RedGreen-Key=${apiKeyOrPlaceholder}"`,
    ].join('\n');
  }

  function openKeyModal(apiKey, subtitle, stream) {
    const dialog = document.getElementById('key-reveal-dialog');
    if (!dialog) return;
    const valueEl = document.getElementById('revealed-api-key');
    const streamRow = document.getElementById('revealed-stream-row');
    const streamEl = document.getElementById('revealed-stream');
    const curlEl = document.getElementById('revealed-curl-snippet');
    const subEl = document.getElementById('key-reveal-subtitle');
    if (valueEl) valueEl.textContent = apiKey;
    if (streamRow && streamEl) {
      if (stream) {
        streamEl.textContent = stream;
        streamRow.hidden = false;
      } else {
        streamEl.textContent = '';
        streamRow.hidden = true;
      }
    }
    if (curlEl) curlEl.textContent = buildTelemetrySnippet(apiKey);
    if (subEl && subtitle) subEl.textContent = subtitle;
    dialog.showModal();
  }

  /* ---------------------------------------------------------------------- */
  /* 7. Sign out                                                            */
  /* ---------------------------------------------------------------------- */
  document.addEventListener('click', async (event) => {
    const btn = event.target.closest?.('[data-logout-btn]');
    if (!btn) return;
    btn.disabled = true;
    const banner = document.getElementById('dashboard-banner') || document.getElementById('connect-banner');
    hideBanner(banner);
    let succeeded = false;
    try {
      const res = await fetch('/api/v1/auth/logout', { method: 'POST', credentials: 'same-origin' });
      if (!res.ok) {
        const err = await readErrorJson(res);
        showBanner(banner, err.error || 'Could not sign out. Please try again.');
        return;
      }
      succeeded = true;
      window.location.assign('/login');
    } catch {
      showBanner(banner, 'Network error while signing out. Please try again.');
    } finally {
      if (!succeeded) {
        btn.disabled = false;
        const menu = document.getElementById('site-menu');
        if (menu?.matches?.(':popover-open') && typeof menu.hidePopover === 'function') {
          try {
            menu.hidePopover();
          } catch {
            // Ignore if already closed
          }
        }
        banner?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' });
      }
    }
  });

  /* ---------------------------------------------------------------------- */
  /* 8. Dashboard: Telemetry Setup & Rotate API Key                         */
  /* ---------------------------------------------------------------------- */
  const setupDialog = document.getElementById('setup-dialog');
  document.addEventListener('click', (event) => {
    const btn = event.target.closest?.('[data-setup-id]');
    if (!btn || !setupDialog) return;
    const nameEl = document.getElementById('setup-project-name');
    const prefixEl = document.getElementById('setup-key-prefix');
    const streamEl = document.getElementById('setup-stream-value');
    const snippetEl = document.getElementById('setup-snippet');
    if (nameEl) nameEl.textContent = btn.dataset.setupName || 'Project';
    if (prefixEl) prefixEl.textContent = btn.dataset.setupPrefix || '';
    if (streamEl) streamEl.textContent = btn.dataset.setupStream || '';
    if (snippetEl) snippetEl.textContent = buildTelemetrySnippet('<YOUR_REDGREEN_KEY>');
    setupDialog.showModal();
  });

  const dashboardBanner = document.getElementById('dashboard-banner');
  const rotateDialog = document.getElementById('rotate-confirm-dialog');
  const rotateConfirmBtn = document.getElementById('rotate-confirm-btn');
  const rotateProjectName = document.getElementById('rotate-project-name');
  let pendingRotate = null;

  document.addEventListener('click', (event) => {
    const btn = event.target.closest?.('[data-rotate-id]');
    if (!btn || !rotateDialog) return;
    pendingRotate = {
      id: btn.dataset.rotateId,
      name: btn.dataset.rotateName || 'this project',
      stream: btn.dataset.rotateStream || '',
    };
    if (rotateProjectName) rotateProjectName.textContent = pendingRotate.name;
    rotateDialog.showModal();
  });

  if (rotateDialog) {
    rotateDialog.addEventListener('close', () => {
      rotateDialog.returnValue = '';
    });
  }

  if (rotateConfirmBtn && rotateDialog) {
    rotateConfirmBtn.addEventListener('click', async () => {
      if (!pendingRotate) return;
      const target = pendingRotate;
      rotateConfirmBtn.disabled = true;
      hideBanner(dashboardBanner);
      try {
        const res = await fetch(`/api/v1/projects/${encodeURIComponent(target.id)}/rotate-key`, {
          method: 'POST',
          credentials: 'same-origin',
        });
        if (!res.ok) {
          rotateDialog.close();
          const err = await readErrorJson(res);
          if (res.status === 401 && err.code === 'GITHUB_REAUTH_REQUIRED') {
            showReauthBanner(dashboardBanner);
          } else {
            showBanner(dashboardBanner, err.error || 'Could not rotate API key.');
          }
          return;
        }
        const data = await res.json();
        const prefixEl = document.querySelector(`[data-prefix-for="${CSS.escape(data.projectId)}"]`);
        if (prefixEl) prefixEl.textContent = `${data.apiKeyPrefix}\u2026`;
        const setupBtn = document.querySelector(`[data-setup-id="${CSS.escape(data.projectId)}"]`);
        if (setupBtn) setupBtn.dataset.setupPrefix = data.apiKeyPrefix;
        rotateDialog.close();
        openKeyModal(
          data.apiKey,
          `New key for ${target.name}. Your previous key is now invalid.`,
          target.stream
        );
      } catch {
        rotateDialog.close();
        showBanner(dashboardBanner, 'Network error while rotating API key. Please try again.');
      } finally {
        rotateConfirmBtn.disabled = false;
        pendingRotate = null;
      }
    });
  }

  /* Deactivate project (required before permanent delete) */
  const deactivateDialog = document.getElementById('deactivate-confirm-dialog');
  const deactivateConfirmBtn = document.getElementById('deactivate-confirm-btn');
  const deactivateProjectName = document.getElementById('deactivate-project-name');
  let pendingDeactivate = null;

  document.addEventListener('click', (event) => {
    const btn = event.target.closest?.('[data-deactivate-id]');
    if (!btn || !deactivateDialog) return;
    pendingDeactivate = {
      id: btn.dataset.deactivateId,
      name: btn.dataset.deactivateName || 'this project',
    };
    if (deactivateProjectName) deactivateProjectName.textContent = pendingDeactivate.name;
    deactivateDialog.showModal();
  });

  if (deactivateDialog) {
    deactivateDialog.addEventListener('close', () => {
      deactivateDialog.returnValue = '';
    });
  }

  if (deactivateConfirmBtn && deactivateDialog) {
    deactivateConfirmBtn.addEventListener('click', async () => {
      if (!pendingDeactivate) return;
      const target = pendingDeactivate;
      deactivateConfirmBtn.disabled = true;
      hideBanner(dashboardBanner);
      try {
        const res = await fetch(`/api/v1/projects/${encodeURIComponent(target.id)}/deactivate`, {
          method: 'POST',
          credentials: 'same-origin',
        });
        if (!res.ok) {
          deactivateDialog.close();
          const err = await readErrorJson(res);
          showBanner(dashboardBanner, err.error || 'Could not deactivate project.');
          return;
        }
        window.location.reload();
      } catch {
        deactivateDialog.close();
        showBanner(dashboardBanner, 'Network error while deactivating project. Please try again.');
      } finally {
        deactivateConfirmBtn.disabled = false;
        pendingDeactivate = null;
      }
    });
  }

  // Reuse the authenticated detail view and update only the changing sections.
  function watchProgress(panel) {
    const seconds = Number(panel?.dataset.refresh);
    if (!seconds) return;
    setTimeout(async () => {
      if (document.hidden || incidentDialog?.open) return watchProgress(panel);
      try {
        const response = await fetch(window.location.href, { credentials: 'same-origin', cache: 'no-store' });
        if (response.redirected || [401, 403, 404].includes(response.status)) return;
        if (response.ok) {
          const page = new DOMParser().parseFromString(await response.text(), 'text/html');
          const next = page.getElementById(panel.id);
          if (!next) return;
          if (panel.id === 'run-list') {
            if (panel.contains(document.activeElement) || panel.isEqualNode(next)) return watchProgress(panel);
            panel.replaceWith(next);
            return watchProgress(next);
          }
          const details = next.querySelector('details');
          if (details && panel.querySelector('details[open]')) details.open = true;
          if (!panel.isEqualNode(next)) {
            panel.replaceWith(next);
            panel = next;
          }
          const fix = document.getElementById('incident-fix');
          const nextFix = page.getElementById('incident-fix');
          if (fix && nextFix) {
            const history = nextFix.querySelector('details');
            if (history && fix.querySelector('details[open]')) history.open = true;
            if (!fix.isEqualNode(nextFix)) fix.replaceWith(nextFix);
          }
          const nextDelete = page.getElementById('delete-incident');
          if (incidentDelete && nextDelete) incidentDelete.disabled = nextDelete.disabled;
          const badges = page.querySelector('.detail-badges');
          if (badges) document.querySelector('.detail-badges')?.replaceWith(badges);
        }
      } catch {
        // Keep the last successful view during transient network failures.
      }
      watchProgress(panel);
    }, seconds * 1000);
  }

  watchProgress(document.getElementById('incident-triage'));
  watchProgress(document.getElementById('run-list'));

  const incidentDialog = document.getElementById('delete-incident-dialog');
  const incidentDelete = document.getElementById('delete-incident');
  const incidentConfirm = document.getElementById('confirm-delete-incident');
  if (incidentDialog && incidentDelete && incidentConfirm) {
    const banner = document.getElementById('incident-banner');
    incidentDelete.addEventListener('click', () => incidentDialog.showModal());
    incidentConfirm.addEventListener('click', async () => {
      incidentDialog.close();
      incidentDelete.disabled = true;
      hideBanner(banner);
      try {
        const id = encodeURIComponent(incidentConfirm.dataset.incidentId);
        const res = await fetch(`/api/v1/incidents/${id}`, { method: 'DELETE', credentials: 'same-origin' });
        if (res.status === 204) {
          window.location.replace('/incidents');
          return;
        }
        const err = await readErrorJson(res);
        showBanner(banner, err.error || 'Could not delete incident.');
      } catch {
        showBanner(banner, 'Network error while deleting incident. Refresh to check its status.');
      } finally {
        incidentDelete.disabled = false;
      }
    });
  }

  /* Delete inactive project permanently */
  const deleteDialog = document.getElementById('delete-confirm-dialog');
  const deleteConfirmBtn = document.getElementById('delete-confirm-btn');
  const deleteProjectName = document.getElementById('delete-project-name');
  let pendingDelete = null;

  document.addEventListener('click', (event) => {
    const btn = event.target.closest?.('[data-delete-id]');
    if (!btn || !deleteDialog) return;
    pendingDelete = {
      id: btn.dataset.deleteId,
      name: btn.dataset.deleteName || 'this project',
    };
    if (deleteProjectName) deleteProjectName.textContent = pendingDelete.name;
    deleteDialog.showModal();
  });

  if (deleteDialog) {
    deleteDialog.addEventListener('close', () => {
      deleteDialog.returnValue = '';
    });
  }

  if (deleteConfirmBtn && deleteDialog) {
    deleteConfirmBtn.addEventListener('click', async () => {
      if (!pendingDelete) return;
      const target = pendingDelete;
      deleteConfirmBtn.disabled = true;
      hideBanner(dashboardBanner);
      try {
        const res = await fetch(`/api/v1/projects/${encodeURIComponent(target.id)}`, {
          method: 'DELETE',
          credentials: 'same-origin',
        });
        if (!res.ok) {
          deleteDialog.close();
          const err = await readErrorJson(res);
          showBanner(dashboardBanner, err.error || 'Could not delete project.');
          return;
        }
        window.location.reload();
      } catch {
        deleteDialog.close();
        showBanner(dashboardBanner, 'Network error while deleting project. Please try again.');
      } finally {
        deleteConfirmBtn.disabled = false;
        pendingDelete = null;
      }
    });
  }

  /* ---------------------------------------------------------------------- */
  /* 9. Connect Repository Page (/projects/new)                             */
  /* ---------------------------------------------------------------------- */
  const connectForm = document.getElementById('connect-project-form');
  if (connectForm) {
    const installSelect = document.getElementById('installation-id');
    const repoSearch = document.getElementById('repo-search');
    const repoList = document.getElementById('repo-list');
    const repoStatus = document.getElementById('repo-status');
    const repoManageActions = document.getElementById('repo-manage-actions');
    const manageReposLink = document.getElementById('manage-repos-link');
    const refreshReposBtn = document.getElementById('refresh-repos-btn');
    const nameInput = document.getElementById('project-name');
    const slugInput = document.getElementById('project-slug');
    const emailInput = document.getElementById('alert-email');
    const banner = document.getElementById('connect-banner');
    const submitBtn = document.getElementById('connect-submit-btn');

    let loadedRepos = [];
    let selectedRepoId = null;
    let userEditedName = false;
    let activeRepoController = null;
    let repoRequestSeq = 0;

    nameInput?.addEventListener('input', () => {
      userEditedName = nameInput.value.trim().length > 0;
    });

    function renderRepos() {
      if (!repoList) return;
      const query = (repoSearch?.value || '').trim().toLowerCase();
      const filtered = loadedRepos.filter((r) =>
        r.fullName.toLowerCase().includes(query)
      );

      repoList.replaceChildren();
      if (filtered.length === 0) {
        const empty = document.createElement('div');
        empty.className = 'muted';
        empty.style.padding = '0.85rem';
        empty.style.fontSize = '0.85rem';
        empty.textContent = loadedRepos.length === 0
          ? 'No repositories found for this installation.'
          : 'No repositories match your search.';
        repoList.append(empty);
        return;
      }

      filtered.forEach((repo) => {
        const label = document.createElement('label');
        label.className = repo.canPush ? 'repo-option' : 'repo-option is-disabled';

        const main = document.createElement('span');
        main.className = 'repo-option-main';

        const radio = document.createElement('input');
        radio.type = 'radio';
        radio.name = 'githubRepoId';
        radio.value = String(repo.githubRepoId);
        radio.disabled = !repo.canPush;
        radio.checked = repo.canPush && selectedRepoId === repo.githubRepoId;
        radio.addEventListener('change', () => {
          selectedRepoId = repo.githubRepoId;
          if (nameInput && !userEditedName) {
            const parts = repo.fullName.split('/');
            nameInput.value = parts[parts.length - 1] || repo.fullName;
          }
          submitBtn.disabled = false;
        });

        const nameSpan = document.createElement('span');
        nameSpan.className = 'repo-option-name';
        nameSpan.textContent = repo.fullName;
        main.append(radio, nameSpan);

        const meta = document.createElement('span');
        meta.className = 'repo-option-meta';

        const branchBadge = document.createElement('span');
        branchBadge.className = 'badge mono';
        branchBadge.textContent = repo.defaultBranch || 'unknown';
        meta.append(branchBadge);

        if (repo.isPrivate) {
          const privBadge = document.createElement('span');
          privBadge.className = 'badge';
          privBadge.textContent = 'Private';
          meta.append(privBadge);
        }

        if (!repo.canPush) {
          const roBadge = document.createElement('span');
          roBadge.className = 'badge badge-warn';
          roBadge.textContent = 'Read-only';
          meta.append(roBadge);
        }

        label.append(main, meta);
        repoList.append(label);
      });
    }

    function syncManageLink() {
      if (!repoManageActions || !manageReposLink || !installSelect) return;
      const selectedOption = installSelect.selectedOptions?.[0];
      const manageUrl = selectedOption?.dataset?.manageUrl || '';
      if (manageUrl) {
        manageReposLink.href = manageUrl;
        repoManageActions.hidden = false;
      } else {
        manageReposLink.href = '#';
        repoManageActions.hidden = true;
      }
    }

    async function loadReposForInstallation(installationUuid) {
      const requestId = ++repoRequestSeq;
      if (activeRepoController) {
        activeRepoController.abort();
        activeRepoController = null;
      }

      loadedRepos = [];
      selectedRepoId = null;
      if (submitBtn) submitBtn.disabled = true;
      hideBanner(banner);
      syncManageLink();

      if (!installationUuid) {
        if (repoStatus) repoStatus.textContent = 'Select a GitHub App installation to list accessible repositories.';
        if (repoList) repoList.replaceChildren();
        return;
      }

      const controller = new AbortController();
      activeRepoController = controller;
      if (repoStatus) repoStatus.textContent = 'Loading repositories from GitHub…';
      if (repoList) repoList.replaceChildren();

      try {
        const res = await fetch(
          `/api/v1/github/installations/${encodeURIComponent(installationUuid)}/repositories`,
          { credentials: 'same-origin', signal: controller.signal }
        );
        if (requestId !== repoRequestSeq) return;
        if (!res.ok) {
          const err = await readErrorJson(res);
          if (requestId !== repoRequestSeq) return;
          if (repoStatus) repoStatus.textContent = '';
          if (res.status === 401 && err.code === 'GITHUB_REAUTH_REQUIRED') {
            showReauthBanner(banner);
          } else {
            showBanner(banner, err.error || 'Could not load repositories.');
          }
          return;
        }
        const repos = await res.json();
        if (requestId !== repoRequestSeq) return;
        loadedRepos = repos;
        const pushable = loadedRepos.filter((r) => r.canPush).length;
        if (repoStatus) {
          repoStatus.textContent = `${loadedRepos.length} repositories found (${pushable} with push access).`;
        }
        renderRepos();
      } catch (err) {
        if (err?.name === 'AbortError' || requestId !== repoRequestSeq) return;
        if (repoStatus) repoStatus.textContent = '';
        showBanner(banner, 'Network error while fetching repositories from GitHub.');
      } finally {
        if (activeRepoController === controller) {
          activeRepoController = null;
        }
      }
    }

    installSelect?.addEventListener('change', () => {
      loadReposForInstallation(installSelect.value);
    });
    refreshReposBtn?.addEventListener('click', () => {
      if (installSelect?.value) loadReposForInstallation(installSelect.value);
    });
    repoSearch?.addEventListener('input', renderRepos);

    if (installSelect?.value) {
      loadReposForInstallation(installSelect.value);
    }

    connectForm.addEventListener('submit', async (event) => {
      event.preventDefault();
      hideBanner(banner);

      if (!connectForm.checkValidity()) {
        connectForm.reportValidity();
        return;
      }
      if (!selectedRepoId) {
        showBanner(banner, 'Please select a repository with push permission.');
        return;
      }

      submitBtn.disabled = true;
      submitBtn.textContent = 'Connecting…';

      const payload = {
        installationId: installSelect.value,
        githubRepoId: selectedRepoId,
        name: nameInput?.value.trim() || null,
        slug: slugInput?.value.trim() || null,
        alertEmail: emailInput?.value.trim() || null,
      };

      try {
        const res = await fetch('/api/v1/projects', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload),
        });
        if (!res.ok) {
          const err = await readErrorJson(res);
          if (res.status === 401 && err.code === 'GITHUB_REAUTH_REQUIRED') {
            showReauthBanner(banner);
          } else {
            showBanner(banner, err.error || 'Could not connect repository.');
          }
          return;
        }
        const created = await res.json();
        openKeyModal(
          created.apiKey,
          `Connected ${created.project.repoFullName} (${created.project.defaultBranch}). Save this key now — it won't be shown again.`,
          created.project.openobserveStream
        );
      } catch {
        showBanner(banner, 'Network error while connecting repository. Please try again.');
      } finally {
        submitBtn.disabled = !selectedRepoId;
        submitBtn.textContent = 'Connect repository';
      }
    });
  }
})();
