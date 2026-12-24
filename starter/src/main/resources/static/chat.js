/*
 * Agent 聊天页面脚本（零依赖，原生 ES2020）。
 *
 * 接口约定（与后端 org.example.scaffold.controller.chat 对应）：
 *   GET    /api/me                                当前用户
 *   GET    /api/chat/sessions                     会话列表
 *   POST   /api/chat/sessions                     分配新会话标识
 *   DELETE /api/chat/sessions/{sessionId}         删除会话
 *   GET    /api/chat/sessions/{sessionId}/messages 历史消息（倒序 + 游标）
 *   POST   /api/chat/runs                         创建 run（202 / 200 幂等）
 *   GET    /api/chat/runs/{runId}                 查询 run 状态
 *   GET    /api/chat/runs/{runId}/stream          SSE 事件流（支持 lastEventId 续流）
 *   POST   /api/chat/runs/{runId}/cancel          取消 run
 *   POST   /api/chat/attachments                   上传附件（multipart，字段名 file）
 *   GET    /api/chat/attachments/{attachmentId}    读取附件字节（缩略图 / 历史展示）
 *   DELETE /api/chat/attachments/{attachmentId}    删除尚未发送的附件
 *   GET    /api/chat/sessions/{sessionId}/pending-confirmations  会话中等待人工确认的工具调用
 *   GET    /api/chat/sessions/{sessionId}/pending-external-executions 会话中等待外部执行的工具调用
 *   GET    /api/chat/sessions/{sessionId}/permission-level        会话当前权限档位与可选档位
 *   PUT    /api/chat/sessions/{sessionId}/permission-level        切换权限档位
 *          （ask / accept_edits / auto / explore / dont_ask / full）
 *
 * SSE 事件：run_started / thinking / content / tool_start / tool_end /
 *          prompt / context / tool_args / tool_result / usage / confirm_required /
 *          external_execution_required / run_completed / run_failed / run_cancelled（后三者为终态）。
 *
 * 思考过程展示：prompt（提示词注入）、context（历史消息注入与可用工具）、
 * tool_args / tool_result（工具入参与结果）与 thinking 一起组成「思考过程」折叠面板，默认折叠。
 *
 * 人工确认（HITL）：工具调用命中 ASK 权限时 Agent 暂停并推送 confirm_required，
 * 页面渲染确认卡片；允许 / 拒绝后以 confirmations 再次创建 run 恢复执行。
 */
(() => {
  'use strict';

  // ========== 常量 ==========

  const STORAGE_API_KEY = 'agentscope.chat.apiKey';
  const STORAGE_SESSION = 'agentscope.chat.activeSession';
  const SESSION_PAGE_SIZE = 50;
  const MESSAGE_PAGE_SIZE = 100;
  const MAX_STREAM_RETRIES = 3;
  const RECONNECT_BASE_DELAY_MS = 800;
  /** 单条消息最多附件数与单文件大小上限（服务端为准，这里只做前置拦截，避免无谓上传）。 */
  const MAX_ATTACHMENTS = 6;
  const MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
  /** 仅发送附件时服务端写入的占位正文，历史消息里需要隐藏。 */
  const ATTACHMENT_PLACEHOLDER = '（附件）';

  /** 终态事件集合。 */
  const TERMINAL_EVENTS = new Set(['run_completed', 'run_failed', 'run_cancelled']);

  /** 会话列表的对话气泡图标（内联 SVG，避免引入图标库）。 */
  const CHAT_ICON_SVG =
    '<svg viewBox="0 0 24 24" width="14" height="14" fill="none" aria-hidden="true">' +
    '<path d="M4 5h16v11H9l-5 4V5z" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"/>' +
    '</svg>';

  // ========== 状态 ==========

  const state = {
    apiKey: localStorage.getItem(STORAGE_API_KEY) || '',
    me: null,
    sessions: [],
    activeSessionId: null,
    /** sessionId -> 消息数组 */
    messagesBySession: {},
    /** sessionId -> { runId, controller, assistantId, lastEventId, retries, terminal } */
    streams: new Map(),
    /** sessionId -> 待发送队列（run 执行中用户继续输入时排队，元素为 { text, attachments }） */
    queued: {},
    /** 输入区待发送附件：[{ id, name, mediaType, size, url, previewUrl }] */
    pendingAttachments: [],
    /** sessionId -> 本会话累计 token 用量 */
    tokens: {},
    /** 出现过失败终态的会话，用于列表标记 */
    failedSessions: new Set(),
    /** sessionId -> 权限档位（ask / accept_edits / auto / explore / dont_ask / full） */
    permissionLevels: {},
    /** 服务端返回的可选档位（含名称与说明），用于渲染选择器 */
    permissionLevelOptions: [],
    /** 尚未创建会话时选择的档位：首次发送创建会话后立即应用 */
    pendingPermissionLevel: null,
    search: '',
    follow: true,
    pendingDelete: null,
    /** 当前线程渲染对应的会话，用于判断是否需要整体重建 */
    renderedSessionId: undefined,
    /** 鉴权图片通过 fetch 拉取生成的 blob URL，切换会话时统一回收 */
    authBlobUrls: new Set(),
  };

  /** 消息 id -> DOM 元素，用于流式增量更新。 */
  const messageElements = new Map();

  // ========== DOM ==========

  const $ = (id) => document.getElementById(id);
  const el = {
    sidebar: $('sidebar'),
    main: $('main'),
    backdrop: $('backdrop'),
    sessions: $('sessions'),
    newChat: $('newChat'),
    search: $('search'),
    accountName: $('accountName'),
    accountState: $('accountState'),
    mobileToggle: $('mobileToggle'),
    title: $('title'),
    scroll: $('scroll'),
    thread: $('thread'),
    toBottom: $('toBottom'),
    error: $('error'),
    errorText: $('errorText'),
    errorClose: $('errorClose'),
    composer: $('composer'),
    composerWrap: $('composerWrap'),
    dropHint: $('dropHint'),
    attachments: $('attachments'),
    attachBtn: $('attachBtn'),
    fileInput: $('fileInput'),
    input: $('input'),
    send: $('send'),
    stop: $('stop'),
    interrupt: $('interrupt'),
    queueHint: $('queueHint'),
    permissionLevel: $('permissionLevel'),
    permissionHint: $('permissionHint'),
    tokenBar: $('tokenBar'),
    tokenParts: $('tokenParts'),
    apiKeyModal: $('apiKeyModal'),
    apiKeyInput: $('apiKeyInput'),
    apiKeySave: $('apiKeySave'),
    apiKeyCancel: $('apiKeyCancel'),
    deleteModal: $('deleteModal'),
    deleteDesc: $('deleteDesc'),
    deleteCancel: $('deleteCancel'),
    deleteConfirm: $('deleteConfirm'),
  };

  // ========== 工具函数 ==========

  /** 生成唯一标识（HTTP 非安全上下文可能没有 randomUUID）。 */
  function uid() {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
    return 'id-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
  }

  function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function nowSeconds(startedAt, end) {
    if (!startedAt) return '';
    const elapsed = Math.max(0, (end || Date.now()) - startedAt);
    return (elapsed / 1000).toFixed(1) + ' 秒';
  }

  function createElement(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  // ========== HTTP ==========

  function authHeaders(extra) {
    const headers = {
      Accept: 'application/json',
      'X-Requested-With': 'XMLHttpRequest',
    };
    if (state.apiKey) headers['X-API-Key'] = state.apiKey;
    return Object.assign(headers, extra || {});
  }

  /** 统一 JSON 请求：401 弹出 API Key 输入，其余非 2xx 抛出带 code/details 的错误。 */
  async function api(path, options = {}) {
    const init = {
      method: options.method || 'GET',
      headers: authHeaders(options.body !== undefined ? { 'Content-Type': 'application/json' } : null),
    };
    if (options.body !== undefined) init.body = JSON.stringify(options.body);
    const response = await fetch(path, init);
    if (response.status === 401) {
      openApiKeyModal();
      throw buildError('AUTH_REQUIRED', '需要身份凭据，请填写 API Key', 401);
    }
    if (!response.ok) {
      let code = 'HTTP_' + response.status;
      let message = '请求失败：' + response.status;
      let details = null;
      try {
        const body = await response.json();
        code = body.code || code;
        message = body.message || message;
        details = body.details || null;
      } catch {
        // 非 JSON 响应保留默认文案
      }
      throw buildError(code, message, response.status, details);
    }
    if (response.status === 204) return null;
    const contentType = response.headers.get('content-type') || '';
    return contentType.includes('application/json') ? response.json() : null;
  }

  /** 释放此前为鉴权附件创建的 blob URL。 */
  function revokeAuthBlobUrls() {
    state.authBlobUrls.forEach((url) => URL.revokeObjectURL(url));
    state.authBlobUrls.clear();
  }

  /**
   * 加载需要鉴权的附件图片：浏览器 img 标签不会携带 X-API-Key，
   * 因此改为 fetch + 认证头拉取字节，再生成 blob URL 赋给图片。
   */
  async function loadAuthenticatedImage(image, url) {
    if (!state.apiKey) {
      image.src = url;
      return;
    }
    const response = await fetch(url, { headers: authHeaders({ Accept: 'image/*,*/*' }) });
    if (response.status === 401) {
      openApiKeyModal();
      return;
    }
    if (!response.ok) {
      image.alt = (image.alt || '图片') + '（加载失败）';
      return;
    }
    const blob = await response.blob();
    const objectUrl = URL.createObjectURL(blob);
    state.authBlobUrls.add(objectUrl);
    image.src = objectUrl;
  }

  function buildError(code, message, status, details) {
    const error = new Error(message);
    error.code = code;
    error.status = status;
    error.details = details;
    return error;
  }

  // ========== 会话与消息数据 ==========

  function currentMessages() {
    if (!state.activeSessionId) return [];
    return state.messagesBySession[state.activeSessionId] || [];
  }

  function findSession(sessionId) {
    return state.sessions.find((item) => item.sessionId === sessionId);
  }

  function sessionTitle(session) {
    return (session && session.title) || '新对话';
  }

  function rememberSession(sessionId) {
    try {
      if (sessionId) sessionStorage.setItem(STORAGE_SESSION, sessionId);
      else sessionStorage.removeItem(STORAGE_SESSION);
    } catch {
      // 隐私模式等场景忽略存储异常
    }
  }

  async function loadMe() {
    try {
      state.me = await api('/api/me');
      el.accountName.textContent = state.me.userId || '未知用户';
      el.accountName.title = state.me.userId || '';
      el.accountState.textContent = state.me.authenticated
        ? '已认证' + (state.me.roles && state.me.roles.length ? ' · ' + state.me.roles.join(' / ') : '')
        : '未开启鉴权（本地默认用户）';
    } catch (error) {
      el.accountName.textContent = '无法获取用户信息';
      el.accountState.textContent = String(error.message || error);
    }
  }

  async function loadSessions() {
    const page = await api('/api/chat/sessions?limit=' + SESSION_PAGE_SIZE);
    state.sessions = (page && page.items) || [];
    renderSessions();
    renderTitle();
  }

  /** 拉取历史消息：服务端按时间倒序返回，这里翻转为正序。 */
  async function loadMessages(sessionId) {
    let items = [];
    try {
      const page = await api(
        '/api/chat/sessions/' + encodeURIComponent(sessionId) + '/messages?limit=' + MESSAGE_PAGE_SIZE
      );
      items = (page && page.items) || [];
    } catch (error) {
      // 新会话尚未产生任何 run，历史接口按不存在处理。
      if (error.status !== 404) throw error;
    }
    state.messagesBySession[sessionId] = items
      .slice()
      .reverse()
      .map((item) => ({
        id: item.messageId,
        role: item.role === 'USER' ? 'user' : 'assistant',
        text: item.content || '',
        attachments: item.attachments || [],
        createdAt: item.createdAt,
      }));
    await loadPendingConfirmations(sessionId);
  }

  async function createSession() {
    const created = await api('/api/chat/sessions', { method: 'POST' });
    return created.sessionId;
  }

  // ========== 人工确认（HITL） ==========

  /** 会话是否存在尚未处理的工具确认卡片。 */
  function hasUnresolvedConfirmation(sessionId) {
    const messages = state.messagesBySession[sessionId] || [];
    return messages.some((item) => item.role === 'confirm' && !item.resolved);
  }

  /** 追加一张工具确认卡片（同一会话只保留一张未处理的卡片）。 */
  function appendConfirmMessage(sessionId, pending) {
    const items = (pending || []).filter((item) => item && item.toolCallId);
    if (!items.length) return;
    const messages = state.messagesBySession[sessionId] || (state.messagesBySession[sessionId] = []);
    const existing = messages.find((item) => item.role === 'confirm' && !item.resolved);
    if (existing) {
      existing.pending = items;
      if (sessionId === state.activeSessionId) renderThread(true);
      return;
    }
    messages.push({
      id: uid(),
      role: 'confirm',
      pending: items,
      resolved: false,
      submitting: false,
      decision: null,
      createdAt: Date.now(),
    });
    if (sessionId === state.activeSessionId) renderThread(true);
  }

  /** 拉取会话中等待确认的工具调用（刷新页面、切换会话后还原卡片）。 */
  async function loadPendingConfirmations(sessionId) {
    let items = [];
    try {
      const response = await api(
        '/api/chat/sessions/' + encodeURIComponent(sessionId) + '/pending-confirmations'
      );
      items = (response && response.items) || [];
    } catch {
      // 会话不存在或接口不可用时忽略：没有待确认卡片即可。
      return;
    }
    if (items.length) appendConfirmMessage(sessionId, items);
  }

  /** 提交确认决定：允许或拒绝本次卡片中的全部工具调用，并接回实时流。 */
  async function submitConfirmation(sessionId, message, confirmed) {
    if (!message || message.resolved || message.submitting) return;
    if (state.streams.has(sessionId)) {
      showError('当前会话仍在生成中，请等待结束后再确认');
      return;
    }
    message.submitting = true;
    if (sessionId === state.activeSessionId) renderMessage(message);

    const decisions = (message.pending || []).map((item) => ({
      toolCallId: item.toolCallId,
      confirmed,
    }));
    const summary = confirmed ? '已允许执行待确认的工具调用' : '已拒绝待确认的工具调用';
    const messages = state.messagesBySession[sessionId] || (state.messagesBySession[sessionId] = []);
    const userMessage = {
      id: uid(),
      role: 'user',
      text: summary,
      attachments: [],
      createdAt: Date.now(),
    };
    const assistantMessage = {
      id: uid(),
      role: 'assistant',
      text: '',
      thinking: '',
      toolCalls: [],
      streaming: true,
      turnStartedAt: Date.now(),
    };

    try {
      const created = await api('/api/chat/runs', {
        method: 'POST',
        body: {
          sessionId,
          input: '',
          idempotencyKey: uid(),
          confirmations: decisions,
        },
      });
      message.resolved = true;
      message.submitting = false;
      message.decision = confirmed ? 'allowed' : 'denied';
      messages.push(userMessage, assistantMessage);
      state.follow = true;
      if (sessionId === state.activeSessionId) renderThread(true);
      hideError();
      startStream(sessionId, created.runId, assistantMessage.id);
    } catch (error) {
      message.submitting = false;
      if (sessionId === state.activeSessionId) renderMessage(message);
      showError('提交确认失败：' + (error.message || error));
    }
  }

  // ========== 权限档位（默认询问 / 自动编辑 / 无需询问 / 只读探索 / 无人值守 / 完全访问） ==========

  /** 按服务端返回的档位列表重建下拉选项，保留当前选中值。 */
  function renderPermissionLevelOptions(levels) {
    if (!el.permissionLevel || !Array.isArray(levels) || !levels.length) return;
    const current = el.permissionLevel.value;
    el.permissionLevel.textContent = '';
    levels.forEach((item) => {
      const option = document.createElement('option');
      option.value = item.value;
      option.textContent = item.label || item.value;
      option.title = item.description || '';
      el.permissionLevel.append(option);
    });
    if (levels.some((item) => item.value === current)) {
      el.permissionLevel.value = current;
    }
  }

  /** 把档位同步到选择器与提示条（level 为空时按已知选项补全说明）。 */
  function applyPermissionLevel(level, description) {
    if (!el.permissionLevel) return;
    const value = level || 'ask';
    const option = (state.permissionLevelOptions || []).find((item) => item.value === value);
    const text = description || (option && option.description) || '';
    if (el.permissionLevel.value !== value) {
      el.permissionLevel.value = value;
    }
    el.permissionLevel.title = text;
    el.permissionLevel.dataset.level = value;
    if (el.permissionHint) {
      // 仅在非默认档位时提示，避免平时占用输入区空间。
      el.permissionHint.hidden = value === 'ask';
      el.permissionHint.textContent = value === 'ask' ? '' : text;
      el.permissionHint.dataset.level = value;
    }
  }

  /** 拉取会话当前权限档位（切换会话、刷新页面后还原选择器）。 */
  async function loadPermissionLevel(sessionId) {
    if (!sessionId) return;
    try {
      const response = await api(
        '/api/chat/sessions/' + encodeURIComponent(sessionId) + '/permission-level'
      );
      if (response && Array.isArray(response.levels) && response.levels.length) {
        state.permissionLevelOptions = response.levels;
        renderPermissionLevelOptions(response.levels);
      }
      state.permissionLevels[sessionId] = response.level;
      if (sessionId === state.activeSessionId) {
        applyPermissionLevel(response.level, response.description);
      }
    } catch {
      // 接口不可用时保持当前选择，不阻断会话切换。
    }
  }

  /** 切换权限档位：会话级持久化，下一次 run 生效；尚未创建会话时先记住，首次发送时应用。 */
  async function changePermissionLevel(level) {
    const sessionId = state.activeSessionId;
    if (!sessionId) {
      state.pendingPermissionLevel = level;
      applyPermissionLevel(level);
      return;
    }
    const previous = state.permissionLevels[sessionId] || 'ask';
    applyPermissionLevel(level);
    try {
      const response = await api(
        '/api/chat/sessions/' + encodeURIComponent(sessionId) + '/permission-level',
        { method: 'PUT', body: { level } }
      );
      state.permissionLevels[sessionId] = response.level;
      applyPermissionLevel(response.level, response.description);
      hideError();
    } catch (error) {
      applyPermissionLevel(previous);
      showError('切换权限档位失败：' + (error.message || error));
    }
  }

  /** 会话创建后应用此前记住的档位（新会话尚未落库时无法提前切换）。 */
  async function applyPendingPermissionLevel(sessionId) {
    const level = state.pendingPermissionLevel;
    if (!level || !sessionId) return;
    state.pendingPermissionLevel = null;
    try {
      const response = await api(
        '/api/chat/sessions/' + encodeURIComponent(sessionId) + '/permission-level',
        { method: 'PUT', body: { level } }
      );
      state.permissionLevels[sessionId] = response.level;
      if (sessionId === state.activeSessionId) {
        applyPermissionLevel(response.level, response.description);
      }
    } catch (error) {
      showError('应用权限档位失败：' + (error.message || error));
    }
  }

  // ========== 发送与事件流 ==========

  /** 提交输入：当前 run 执行中时进入排队，等 run 结束后自动发送。 */
  async function send() {
    const text = el.input.value.trim();
    const attachments = takePendingAttachments();
    if (!text && !attachments.length) {
      restorePendingAttachments(attachments);
      return;
    }
    const activeId = state.activeSessionId;
    // 存在未处理的工具确认时必须先确认：否则服务端会拒绝执行并让会话保持暂停状态。
    if (activeId && hasUnresolvedConfirmation(activeId)) {
      restorePendingAttachments(attachments);
      showError('当前会话有等待确认的工具调用，请先在上方允许或拒绝');
      return;
    }
    if (activeId && state.streams.has(activeId)) {
      const queue = state.queued[activeId] || (state.queued[activeId] = []);
      queue.push({ text, attachments });
      el.input.value = '';
      autoGrow();
      updateComposer();
      return;
    }
    await sendNow(text, attachments);
  }

  /** 立即发送一条消息并创建 run（不做排队判断）。 */
  async function sendNow(text, attachments) {
    const payloadAttachments = attachments || [];
    el.input.value = '';
    autoGrow();
    hideError();

    let sessionId = state.activeSessionId;
    try {
      if (!sessionId) {
        sessionId = await createSession();
        state.activeSessionId = sessionId;
        state.messagesBySession[sessionId] = [];
        rememberSession(sessionId);
        renderSessions();
        renderTitle();
        await applyPendingPermissionLevel(sessionId);
      }
    } catch (error) {
      el.input.value = text;
      showError('创建会话失败：' + (error.message || error));
      return;
    }

    const userMessage = {
      id: uid(),
      role: 'user',
      text,
      attachments: payloadAttachments,
      createdAt: Date.now(),
    };
    const assistantMessage = {
      id: uid(),
      role: 'assistant',
      text: '',
      thinking: '',
      toolCalls: [],
      streaming: true,
      turnStartedAt: Date.now(),
    };
    const messages = state.messagesBySession[sessionId] || (state.messagesBySession[sessionId] = []);
    messages.push(userMessage, assistantMessage);
    state.follow = true;
    renderThread(true);

    try {
      const created = await api('/api/chat/runs', {
        method: 'POST',
        body: {
          sessionId,
          input: text,
          idempotencyKey: uid(),
          attachmentIds: payloadAttachments.map((item) => item.id),
        },
      });
      startStream(sessionId, created.runId, assistantMessage.id);
    } catch (error) {
      // 发送失败：把输入与附件放回输入区，便于用户重试。
      restorePendingAttachments(payloadAttachments);
      if (error.code === 'RUN_ALREADY_ACTIVE' && error.details && error.details.activeRunId) {
        // 会话已有运行中的任务：撤回乐观插入的消息，改为接上现有 run。
        messages.splice(messages.indexOf(userMessage), 2);
        renderThread(true);
        el.input.value = text;
        autoGrow();
        updateComposer();
        showError('该会话已有运行中的任务，已为你接上实时输出（本次内容未发送）');
        attachRun(sessionId, error.details.activeRunId);
        return;
      }
      messages.splice(messages.indexOf(assistantMessage), 1);
      messages.push({ id: uid(), role: 'system', text: '发送失败：' + (error.message || error) });
      renderThread(true);
      el.input.value = text;
      autoGrow();
      updateComposer();
      showError(error.message || String(error));
    }
  }

  /** 中断当前 run 并立即发送新消息（思考过程中随时插话）。 */
  async function interruptAndSend() {
    const text = el.input.value.trim();
    const attachments = takePendingAttachments();
    const sessionId = state.activeSessionId;
    const stream = sessionId && state.streams.get(sessionId);
    if ((!text && !attachments.length) || !stream) {
      restorePendingAttachments(attachments);
      return;
    }
    el.input.value = '';
    autoGrow();
    updateComposer();
    try {
      await api('/api/chat/runs/' + encodeURIComponent(stream.runId) + '/cancel', { method: 'POST' });
    } catch (error) {
      el.input.value = text;
      restorePendingAttachments(attachments);
      updateComposer();
      showError('中断失败：' + (error.message || error));
      return;
    }
    await waitForTerminal(sessionId, stream);
    await sendNow(text, attachments);
  }

  /** 等待当前 run 进入终态，避免新 run 撞上「同一会话单活跃 run」约束。 */
  async function waitForTerminal(sessionId, stream) {
    const deadline = Date.now() + 20000;
    while (Date.now() < deadline) {
      if (!state.streams.has(sessionId)) return true;
      const status = await fetchRunStatus(stream.runId);
      if (status && isTerminalStatus(status.status)) return true;
      await delay(200);
    }
    return false;
  }

  /** run 结束后自动发送队列中的下一条消息。 */
  function flushQueue(sessionId) {
    const queue = state.queued[sessionId];
    if (!queue || !queue.length) return;
    const next = queue.shift();
    if (!queue.length) delete state.queued[sessionId];
    updateComposer();
    if (sessionId !== state.activeSessionId) return;
    sendNow(next.text, next.attachments).catch((error) =>
      showError('排队消息发送失败：' + (error.message || error))
    );
  }

  /** 为已有 run 建立流式订阅（页面刷新后重连、409 冲突接管时使用）。 */
  function attachRun(sessionId, runId) {
    if (state.streams.has(sessionId)) return;
    const messages = state.messagesBySession[sessionId] || (state.messagesBySession[sessionId] = []);
    const hasStreaming = messages.some((m) => m.role === 'assistant' && m.streaming);
    let assistantId;
    if (hasStreaming) {
      assistantId = messages.find((m) => m.role === 'assistant' && m.streaming).id;
    } else {
      const placeholder = {
        id: uid(),
        role: 'assistant',
        text: '',
        thinking: '',
        toolCalls: [],
        streaming: true,
        turnStartedAt: Date.now(),
      };
      messages.push(placeholder);
      assistantId = placeholder.id;
      if (sessionId === state.activeSessionId) renderThread(true);
    }
    startStream(sessionId, runId, assistantId);
  }

  function startStream(sessionId, runId, assistantId) {
    const stream = {
      runId,
      assistantId,
      controller: new AbortController(),
      lastEventId: '',
      retries: 0,
      terminal: false,
    };
    state.streams.set(sessionId, stream);
    state.failedSessions.delete(sessionId);
    renderSessions();
    updateComposer();
    subscribe(sessionId, stream).catch((error) => {
      if (stream.controller.signal.aborted) return;
      appendSystemMessage(sessionId, '事件流中断：' + (error.message || error));
      state.failedSessions.add(sessionId);
    }).finally(() => {
      if (state.streams.get(sessionId) === stream) state.streams.delete(sessionId);
      finalizeStream(sessionId, stream);
      renderSessions();
      updateComposer();
      loadSessions().catch(() => {});
      flushQueue(sessionId);
    });
  }

  /** 订阅 SSE：支持断线后按 lastEventId 续流，流结束但未终态时回查 run 状态。 */
  async function subscribe(sessionId, stream) {
    while (!stream.controller.signal.aborted) {
      const query = stream.lastEventId ? '?lastEventId=' + encodeURIComponent(stream.lastEventId) : '';
      const url = '/api/chat/runs/' + encodeURIComponent(stream.runId) + '/stream' + query;
      let response;
      try {
        response = await fetch(url, {
          headers: authHeaders({ Accept: 'text/event-stream' }),
          signal: stream.controller.signal,
        });
      } catch (error) {
        if (stream.controller.signal.aborted) return;
        if (!canRetry(stream)) throw error;
        await delay(RECONNECT_BASE_DELAY_MS * stream.retries);
        continue;
      }

      if (response.status === 401) {
        openApiKeyModal();
        throw buildError('AUTH_REQUIRED', '需要身份凭据，请填写 API Key', 401);
      }
      if (response.status === 410) {
        // 事件游标已过期：放弃实时流，改为回放历史消息。
        await reloadMessages(sessionId);
        return;
      }
      if (!response.ok || !response.body) {
        throw buildError('HTTP_' + response.status, '订阅事件流失败：' + response.status, response.status);
      }

      let readError = null;
      try {
        await readFrames(sessionId, stream, response.body);
      } catch (error) {
        if (stream.controller.signal.aborted) return;
        readError = error;
      }
      if (stream.terminal) return;

      if (readError) {
        if (!canRetry(stream)) throw readError;
        await delay(RECONNECT_BASE_DELAY_MS * stream.retries);
        continue;
      }

      // 流正常结束但没有终态事件：查询 run 状态，仍在执行则继续订阅。
      const status = await fetchRunStatus(stream.runId);
      if (status && isTerminalStatus(status.status)) {
        applyRunStatus(sessionId, stream, status);
        return;
      }
      if (!canRetry(stream)) return;
      await delay(RECONNECT_BASE_DELAY_MS * stream.retries);
    }
  }

  function canRetry(stream) {
    stream.retries += 1;
    return stream.retries <= MAX_STREAM_RETRIES;
  }

  async function readFrames(sessionId, stream, body) {
    const reader = body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const parts = buffer.split('\n\n');
        buffer = parts.pop() || '';
        for (const part of parts) {
          const frame = parseFrame(part);
          if (!frame) continue;
          if (frame.id) stream.lastEventId = frame.id;
          stream.retries = 0;
          if (applyFrame(sessionId, stream, frame)) {
            stream.terminal = true;
            return;
          }
        }
      }
    } finally {
      try {
        reader.cancel();
      } catch {
        // 读取器已关闭时忽略
      }
    }
  }

  /** 解析单个 SSE 帧；注释行（心跳）与无 data 的帧返回 null。 */
  function parseFrame(raw) {
    let event = '';
    let id = '';
    const dataLines = [];
    for (const line of raw.split('\n')) {
      if (!line || line.startsWith(':')) continue;
      const index = line.indexOf(':');
      const field = index === -1 ? line : line.slice(0, index);
      const value = index === -1 ? '' : line.slice(index + 1).replace(/^ /, '');
      if (field === 'event') event = value;
      else if (field === 'id') id = value;
      else if (field === 'data') dataLines.push(value);
    }
    if (!dataLines.length) return null;
    let data = {};
    try {
      data = JSON.parse(dataLines.join('\n'));
    } catch {
      data = {};
    }
    return { event, id, data };
  }

  /** 把一帧事件应用到助手消息；返回 true 表示收到终态事件。 */
  function applyFrame(sessionId, stream, frame) {
    const message = findAssistant(sessionId, stream.assistantId);
    const data = frame.data || {};
    if (message) {
      switch (frame.event) {
        case 'thinking':
          message.thinking = (message.thinking || '') + (data.delta || '');
          if (!message.thinkingStartedAt) message.thinkingStartedAt = Date.now();
          break;
        case 'content':
          freezeThinking(message);
          message.text = (message.text || '') + (data.delta || '');
          break;
        case 'tool_start':
          freezeThinking(message);
          message.toolCalls = message.toolCalls || [];
          message.toolCalls.push({
            id: data.toolCallId || uid(),
            name: data.name || 'tool',
            status: 'running',
            startedAt: Date.now(),
            args: '',
            result: '',
          });
          break;
        case 'tool_end':
          finishToolCall(message, data);
          break;
        case 'prompt':
          // 提示词注入：系统提示词或运行时 hint。
          message.prompts = message.prompts || [];
          message.prompts.push({ source: data.name || 'hint', text: data.delta || '' });
          break;
        case 'context':
          // 历史消息注入：一次模型调用前送入模型的消息列表与可用工具。
          message.contexts = message.contexts || [];
          message.contexts.push({
            callIndex: data.callIndex || message.contexts.length + 1,
            items: data.items || [],
            toolNames: data.toolNames || [],
          });
          break;
        case 'tool_args':
          appendToolText(message, data, 'args');
          break;
        case 'tool_result':
          appendToolText(message, data, 'result');
          break;
        case 'usage':
          applyUsage(sessionId, message, data);
          break;
        default:
          break;
      }
    }

    // 工具确认卡片与助手消息无关：即使没有占位消息也要追加。
    if (frame.event === 'confirm_required') {
      appendConfirmMessage(sessionId, data.pendingToolCalls || []);
    }

    if (TERMINAL_EVENTS.has(frame.event)) {
      if (frame.event === 'run_failed') {
        appendSystemMessage(sessionId, '任务失败：' + (data.message || data.code || '未知错误'));
        state.failedSessions.add(sessionId);
      } else if (frame.event === 'run_cancelled') {
        appendSystemMessage(sessionId, '已停止生成');
      }
      if (message) {
        settleMessage(message);
        renderMessage(message);
      }
      return true;
    }
    if (message) renderMessage(message);
    return false;
  }

  /** 用 run 状态查询结果补齐终态（事件流提前结束时的兜底）。 */
  function applyRunStatus(sessionId, stream, run) {
    const message = findAssistant(sessionId, stream.assistantId);
    if (run.status === 'FAILED') {
      appendSystemMessage(sessionId, '任务失败：' + (run.errorMessage || run.errorCode || '未知错误'));
      state.failedSessions.add(sessionId);
    } else if (run.status === 'CANCELLED') {
      appendSystemMessage(sessionId, '已停止生成');
    }
    if (message) {
      settleMessage(message);
      renderMessage(message);
    }
    stream.terminal = true;
  }

  async function fetchRunStatus(runId) {
    try {
      return await api('/api/chat/runs/' + encodeURIComponent(runId));
    } catch {
      return null;
    }
  }

  function isTerminalStatus(status) {
    return status === 'COMPLETED' || status === 'FAILED' || status === 'CANCELLED';
  }

  function findAssistant(sessionId, messageId) {
    const messages = state.messagesBySession[sessionId] || [];
    return messages.find((item) => item.id === messageId);
  }

  function appendSystemMessage(sessionId, text) {
    const messages = state.messagesBySession[sessionId] || (state.messagesBySession[sessionId] = []);
    messages.push({ id: uid(), role: 'system', text });
    if (sessionId === state.activeSessionId) renderThread(true);
  }

  /** 思考阶段结束：固化已耗时，停止计时。 */
  function freezeThinking(message) {
    if (message.thinkingStartedAt === undefined) return;
    message.thinkingCost = (message.thinkingCost || 0) + Math.max(0, Date.now() - message.thinkingStartedAt);
    message.thinkingStartedAt = undefined;
  }

  function finishToolCall(message, data) {
    const steps = message.toolCalls || [];
    let matched = null;
    for (let i = steps.length - 1; i >= 0; i--) {
      if (steps[i].status !== 'running') continue;
      if (data.toolCallId ? steps[i].id === data.toolCallId : steps[i].name === data.name) {
        matched = steps[i];
        break;
      }
    }
    if (!matched) {
      matched = {
        id: data.toolCallId || uid(),
        name: data.name || 'tool',
        startedAt: Date.now(),
        args: '',
        result: '',
      };
      steps.push(matched);
      message.toolCalls = steps;
    }
    const state_ = data.state || 'SUCCESS';
    matched.state = state_;
    matched.status = state_ === 'SUCCESS' || state_ === 'OK' ? 'done' : 'error';
    matched.finishedAt = Date.now();
    if (typeof data.durationMs === 'number') matched.durationMs = data.durationMs;
  }

  /** 把工具入参 / 结果增量追加到对应工具调用（用于展示完整调用过程）。 */
  function appendToolText(message, data, field) {
    const steps = message.toolCalls || [];
    let matched = null;
    for (let i = steps.length - 1; i >= 0; i--) {
      if (data.toolCallId ? steps[i].id === data.toolCallId : steps[i].name === data.name) {
        matched = steps[i];
        break;
      }
    }
    if (!matched) {
      matched = {
        id: data.toolCallId || uid(),
        name: data.name || 'tool',
        status: 'running',
        startedAt: Date.now(),
        args: '',
        result: '',
      };
      steps.push(matched);
      message.toolCalls = steps;
    }
    matched[field] = (matched[field] || '') + (data.delta || '');
  }

  /** 累计 token 用量并刷新底部状态栏（按输入 / 输出 / 缓存 / 推理 / 工具提示分部分展示）。 */
  function applyUsage(sessionId, message, data) {
    let usage = null;
    try {
      usage = typeof data.usageJson === 'string' ? JSON.parse(data.usageJson) : data.usageJson;
    } catch {
      usage = null;
    }
    if (!usage) return;
    message.usage = usage;
    const totals = state.tokens[sessionId] || (state.tokens[sessionId] = {
      calls: 0,
      inputTokens: 0,
      outputTokens: 0,
      cachedTokens: 0,
      cacheCreationTokens: 0,
      reasoningTokens: 0,
      toolUsePromptTokens: 0,
      totalTokens: 0,
    });
    totals.calls += 1;
    totals.inputTokens += usage.inputTokens || 0;
    totals.outputTokens += usage.outputTokens || 0;
    totals.cachedTokens += usage.cachedTokens || 0;
    totals.cacheCreationTokens += usage.cacheCreationTokens || 0;
    totals.reasoningTokens += usage.reasoningTokens || 0;
    totals.toolUsePromptTokens += usage.toolUsePromptTokens || 0;
    totals.totalTokens += usage.totalTokens || 0;
    renderTokens();
  }

  /** 渲染底部 token 统计条。 */
  function renderTokens() {
    const totals = state.activeSessionId ? state.tokens[state.activeSessionId] : null;
    if (!totals || !totals.calls) {
      el.tokenBar.hidden = true;
      return;
    }
    el.tokenBar.hidden = false;
    el.tokenParts.textContent = '';
    const parts = [
      ['输入', totals.inputTokens],
      ['输出', totals.outputTokens],
      ['缓存命中', totals.cachedTokens],
      ['缓存写入', totals.cacheCreationTokens],
      ['推理', totals.reasoningTokens],
      ['工具提示', totals.toolUsePromptTokens],
      ['合计', totals.totalTokens],
    ];
    for (const [label, value] of parts) {
      const chip = createElement('span', 'token-chip' + (label === '合计' ? ' is-total' : ''));
      chip.append(createElement('small', '', label), createElement('strong', '', String(value)));
      el.tokenParts.append(chip);
    }
    el.tokenParts.append(
      createElement('span', 'token-calls', '模型调用 ' + totals.calls + ' 次')
    );
  }

  /** 收敛一条助手消息：停止流式标记、固化计时并把运行中的工具调用标记为完成。 */
  function settleMessage(message) {
    freezeThinking(message);
    message.streaming = false;
    message.turnFinishedAt = message.turnFinishedAt || Date.now();
    (message.toolCalls || []).forEach((step) => {
      if (step.status === 'running') {
        step.status = 'done';
        step.finishedAt = Date.now();
      }
    });
  }

  /** 流结束后的收尾：本地没有正文时回放历史消息，避免出现空白回答。 */
  function finalizeStream(sessionId, stream) {
    const message = findAssistant(sessionId, stream.assistantId);
    if (message && message.streaming) settleMessage(message);
    if (!message || (!message.text && !message.thinking)) {
      reloadMessages(sessionId).catch(() => {});
      return;
    }
    if (sessionId === state.activeSessionId) renderMessage(message);
  }

  async function reloadMessages(sessionId) {
    if (state.streams.has(sessionId)) return;
    await loadMessages(sessionId);
    // 回放历史会整体替换本地消息列表：未处理的确认卡片需要按服务端状态重新还原，
    // 否则「无正文的 run」（例如拒绝工具调用后）结束后卡片会消失。
    await loadPendingConfirmations(sessionId);
    if (sessionId === state.activeSessionId) renderThread(true);
  }

  async function cancelActive() {
    const sessionId = state.activeSessionId;
    const stream = sessionId && state.streams.get(sessionId);
    if (!stream) return;
    try {
      await api('/api/chat/runs/' + encodeURIComponent(stream.runId) + '/cancel', { method: 'POST' });
    } catch (error) {
      showError('取消失败：' + (error.message || error));
    }
  }

  // ========== 渲染：会话列表 ==========

  function renderSessions() {
    const keyword = state.search.trim().toLowerCase();
    const visible = state.sessions.filter(
      (session) => !keyword || sessionTitle(session).toLowerCase().includes(keyword)
    );
    el.sessions.textContent = '';
    if (!visible.length) {
      el.sessions.append(
        createElement('p', 'history-empty', keyword ? '没有找到相关对话' : '暂无对话')
      );
      return;
    }
    for (const session of visible) {
      const isActive = session.sessionId === state.activeSessionId;
      const isRunning = state.streams.has(session.sessionId) || session.running === true;
      const isFailed = state.failedSessions.has(session.sessionId);

      const row = createElement('div', 'history-row' + (isActive ? ' is-active' : ''));
      const button = createElement('button', 'session');
      button.type = 'button';
      button.title = sessionTitle(session);
      if (isActive) button.setAttribute('aria-current', 'page');

      const icon = createElement('span', 'session-icon');
      if (isRunning) {
        icon.append(createElement('span', 'status-dot'));
      } else if (isFailed) {
        icon.textContent = '!';
      } else {
        icon.innerHTML = CHAT_ICON_SVG;
      }
      button.append(icon, createElement('span', 'session-title', sessionTitle(session)));

      if (isRunning) button.append(createElement('span', 'session-badge', '生成中'));
      else if (isFailed) button.append(createElement('span', 'session-badge is-failed', '异常'));

      button.addEventListener('click', () => {
        selectSession(session.sessionId).catch((error) => showError(String(error.message || error)));
      });

      const remove = createElement('button', 'session-delete', '×');
      remove.type = 'button';
      remove.title = '删除对话';
      remove.setAttribute('aria-label', '删除对话：' + sessionTitle(session));
      remove.addEventListener('click', (event) => {
        event.stopPropagation();
        openDeleteModal(session);
      });

      row.append(button, remove);
      el.sessions.append(row);
    }
  }

  function renderTitle() {
    const session = findSession(state.activeSessionId);
    const title = session ? sessionTitle(session) : '新对话';
    el.title.textContent = title;
    el.title.title = title;
  }

  // ========== 渲染：消息线程 ==========

  /** 整体重建当前会话的消息区（切换会话、加载历史、流结束补齐时调用）。 */
  function renderThread(force) {
    if (!force && state.renderedSessionId === state.activeSessionId) {
      currentMessages().forEach(renderMessage);
      return;
    }
    state.renderedSessionId = state.activeSessionId;
    messageElements.clear();
    el.thread.textContent = '';
    const messages = currentMessages();
    el.thread.classList.toggle('is-empty', messages.length === 0);
    if (!messages.length) {
      el.thread.append(buildWelcome());
      return;
    }
    for (const message of messages) {
      const node = buildMessageNode(message);
      messageElements.set(message.id, node);
      el.thread.append(node);
    }
    scrollToBottom(true);
  }

  function buildWelcome() {
    const wrap = createElement('div', 'welcome');
    const symbol = createElement('div', 'welcome-symbol');
    symbol.setAttribute('aria-hidden', 'true');
    symbol.innerHTML =
      '<svg viewBox="0 0 24 24" width="28" height="28" fill="none">' +
      '<path d="M12 3a9 9 0 1 0 9 9" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>' +
      '<circle cx="12" cy="12" r="3.2" fill="currentColor"/></svg>';
    const hints = createElement('div', 'welcome-hints');
    for (const text of ['帮我梳理一下思路', '写一段代码', '解释一个概念']) {
      const chip = createElement('button', 'welcome-chip', text);
      chip.type = 'button';
      chip.addEventListener('click', () => {
        el.input.value = text;
        autoGrow();
        updateComposer();
        el.input.focus();
      });
      hints.append(chip);
    }
    wrap.append(
      symbol,
      createElement('span', 'welcome-eyebrow', 'AI 助手'),
      createElement('h2', '', '今天想聊点什么？'),
      createElement('p', '', '发送消息开始对话，支持流式输出、思考过程与工具调用展示。'),
      hints
    );
    return wrap;
  }

  /** 创建消息节点；助手消息的各子区域挂在 node.parts 上便于增量更新。 */
  function buildMessageNode(message) {
    const node = createElement('article', 'message message-' + message.role);
    node.parts = {};
    if (message.role === 'user') {
      const bubble = createElement('div', 'user-bubble');
      const attachments = createElement('div', 'msg-attachments');
      const text = createElement('div', 'user-text');
      bubble.append(attachments, text);
      node.parts.bubble = bubble;
      node.parts.attachments = attachments;
      node.parts.text = text;
      node.append(bubble);
    } else if (message.role === 'assistant') {
      const heading = createElement('div', 'answer-heading');
      const avatar = createElement('span', 'agent-avatar', 'A');
      avatar.setAttribute('aria-hidden', 'true');
      heading.append(avatar, createElement('strong', '', 'Agent'));
      const status = createElement('span', 'answer-status');
      heading.append(status);
      node.parts.status = status;

      const answer = createElement('div', 'answer');
      const inject = buildPanel('inject');
      const thinking = buildPanel('thinking');
      const tools = buildPanel('tools');
      const body = createElement('div', 'markdown-body');
      const actions = createElement('div', 'answer-actions');
      const copy = createElement('button', 'btn btn-text copy-btn', '复制回答');
      copy.type = 'button';
      copy.setAttribute('aria-label', '复制回答');
      copy.addEventListener('click', () => copyText(message.id, copy));
      actions.append(copy);

      answer.append(inject.panel, thinking.panel, tools.panel, body, actions);
      node.parts.inject = inject;
      node.parts.thinking = thinking;
      node.parts.tools = tools;
      node.parts.body = body;
      node.parts.actions = actions;
      node.append(heading, answer);
    } else if (message.role === 'confirm') {
      const card = createElement('div', 'confirm-card');
      node.parts.card = card;
      node.append(card);
    } else {
      const box = createElement('div', 'system-message');
      node.parts.box = box;
      node.append(box);
    }
    updateMessageNode(node, message);
    return node;
  }

  function buildPanel(kind) {
    const panel = createElement('details', 'panel panel-' + kind);
    const summary = createElement('summary', '');
    const label = createElement('span', 'panel-label', '');
    const icon = createElement('span', 'panel-icon');
    icon.setAttribute('aria-hidden', 'true');
    summary.append(icon, label);
    const body = createElement('div', 'panel-body');
    panel.append(summary, body);
    return { panel, label, body };
  }

  /** 渲染「提示词注入 / 历史消息注入」面板：一次 ReAct 过程中的完整注入内容。 */
  function renderInjectPanel(inject, message) {
    const prompts = message.prompts || [];
    const contexts = message.contexts || [];
    inject.panel.hidden = prompts.length === 0 && contexts.length === 0;
    inject.body.textContent = '';
    for (const prompt of prompts) {
      const block = createElement('div', 'trace-block');
      block.append(createElement('div', 'trace-title', '提示词注入 · ' + prompt.source));
      block.append(createElement('pre', 'trace-pre', prompt.text || ''));
      inject.body.append(block);
    }
    for (const context of contexts) {
      const items = context.items || [];
      const block = createElement('div', 'trace-block');
      block.append(
        createElement(
          'div',
          'trace-title',
          '第 ' + context.callIndex + ' 次模型调用 · 注入 ' + items.length + ' 条消息'
        )
      );
      const list = createElement('ul', 'trace-items');
      for (const item of items) {
        const row = createElement('li', 'trace-item' + (item.latest ? ' is-latest' : ''));
        row.append(
          createElement('span', 'trace-role', item.role + (item.latest ? '（本轮输入）' : ''))
        );
        row.append(createElement('pre', 'trace-pre', item.text || ''));
        list.append(row);
      }
      block.append(list);
      const toolNames = context.toolNames || [];
      if (toolNames.length) {
        block.append(createElement('div', 'trace-tools', '可用工具：' + toolNames.join('、')));
      }
      inject.body.append(block);
    }
  }

  /** 增量更新（或创建）一条消息的 DOM。 */
  function renderMessage(message) {
    if (state.renderedSessionId !== state.activeSessionId) return;
    let node = messageElements.get(message.id);
    if (!node) {
      node = buildMessageNode(message);
      messageElements.set(message.id, node);
      el.thread.classList.remove('is-empty');
      el.thread.append(node);
    } else {
      updateMessageNode(node, message);
    }
    if (state.follow) scrollToBottom(false);
  }

  function updateMessageNode(node, message) {
    const parts = node.parts;
    if (message.role === 'user') {
      const attachments = message.attachments || [];
      const text = message.text || '';
      // 仅发送附件时服务端写入占位正文，这里不展示。
      parts.text.textContent = attachments.length && text === ATTACHMENT_PLACEHOLDER ? '' : text;
      renderMessageAttachments(parts.attachments, attachments);
      return;
    }
    if (message.role === 'system') {
      parts.box.textContent = message.text || '';
      return;
    }
    if (message.role === 'confirm') {
      renderConfirmCard(node, message);
      return;
    }
    updateMessageMeta(node, message);
    renderInjectPanel(parts.inject, message);
    parts.thinking.panel.hidden = !message.thinking;
    parts.thinking.body.textContent = '';
    if (message.thinking) {
      const pre = createElement('pre', '', message.thinking);
      parts.thinking.body.append(pre);
    }

    const steps = message.toolCalls || [];
    parts.tools.panel.hidden = steps.length === 0;
    parts.tools.body.textContent = '';
    if (steps.length) {
      const list = createElement('ul', 'tool-steps');
      for (const step of steps) {
        const item = createElement('li', 'tool-step is-' + step.status);
        const head = createElement('div', 'tool-head');
        head.append(
          createElement('span', 'tool-state'),
          createElement('span', 'tool-name', step.name),
          createElement('small', '', toolCost(step))
        );
        item.append(head);
        if (step.args) {
          item.append(createElement('div', 'tool-label', '入参'));
          item.append(createElement('pre', 'tool-pre', step.args));
        }
        if (step.result) {
          item.append(createElement('div', 'tool-label', '结果'));
          item.append(createElement('pre', 'tool-pre', step.result));
        }
        list.append(item);
      }
      parts.tools.body.append(list);
    }

    parts.body.innerHTML = renderMarkdown(message.text || '');
    node.classList.toggle('is-streaming', !!message.streaming);
    if (message.streaming) {
      if (message.text) {
        const cursor = createElement('span', 'cursor');
        cursor.setAttribute('aria-hidden', 'true');
        parts.body.append(cursor);
      } else {
        const working = createElement('span', 'working');
        working.setAttribute('role', 'status');
        const spinner = document.createElement('progress');
        spinner.className = 'spinner';
        spinner.setAttribute('aria-label', '正在生成');
        working.append(spinner, createElement('span', 'working-text', '正在整理思路'));
        parts.body.append(working);
      }
    }
    parts.actions.hidden = message.streaming || !message.text;
  }

  /** 渲染工具确认卡片：工具名 + 入参 + 允许/拒绝按钮；已处理后只展示结果。 */
  function renderConfirmCard(node, message) {
    const card = node.parts.card;
    card.textContent = '';
    card.classList.toggle('is-resolved', !!message.resolved);
    card.append(createElement('div', 'confirm-title', '需要你确认工具调用'));
    card.append(
      createElement('div', 'confirm-desc', '以下工具调用涉及高风险操作，确认后 Agent 才会继续执行。')
    );
    const list = createElement('ul', 'confirm-list');
    for (const item of message.pending || []) {
      const row = createElement('li', 'confirm-item');
      row.append(createElement('div', 'confirm-tool', item.name || 'tool'));
      if (item.inputJson) {
        row.append(createElement('pre', 'confirm-input', prettyJson(item.inputJson)));
      }
      list.append(row);
    }
    card.append(list);
    if (message.resolved) {
      card.append(
        createElement(
          'div',
          'confirm-result',
          message.decision === 'allowed' ? '已允许执行' : '已拒绝执行'
        )
      );
      return;
    }
    const actions = createElement('div', 'confirm-actions');
    const allow = createElement('button', 'btn btn-primary', message.submitting ? '处理中…' : '允许执行');
    allow.type = 'button';
    allow.disabled = !!message.submitting;
    allow.addEventListener('click', () => submitConfirmation(state.activeSessionId, message, true));
    const deny = createElement('button', 'btn btn-default', message.submitting ? '处理中…' : '拒绝执行');
    deny.type = 'button';
    deny.disabled = !!message.submitting;
    deny.addEventListener('click', () => submitConfirmation(state.activeSessionId, message, false));
    actions.append(allow, deny);
    card.append(actions);
  }

  /** 工具入参 JSON 尽量美化展示，解析失败时原样输出。 */
  function prettyJson(raw) {
    try {
      return JSON.stringify(JSON.parse(raw), null, 2);
    } catch {
      return String(raw);
    }
  }

  /** 只更新耗时相关的文案，避免定时刷新时重绘正文。 */
  function updateMessageMeta(node, message) {
    const parts = node.parts;
    const statusText = message.streaming ? '正在回答' : '为你解答';
    const turnCost = message.turnStartedAt
      ? nowSeconds(message.turnStartedAt, message.streaming ? Date.now() : message.turnFinishedAt)
      : '';
    parts.status.textContent = turnCost ? statusText + ' · ' + turnCost : statusText;

    const thinkingActive = message.streaming && message.thinkingStartedAt !== undefined;
    const thinkingCost = thinkingActive
      ? (message.thinkingCost || 0) + Math.max(0, Date.now() - message.thinkingStartedAt)
      : message.thinkingCost;
    const thinkingLabel = thinkingActive ? '正在思考' : '已思考';
    parts.thinking.label.textContent =
      typeof thinkingCost === 'number' && thinkingCost > 0
        ? thinkingLabel + ' · ' + (thinkingCost / 1000).toFixed(1) + ' 秒'
        : thinkingLabel;

    const steps = message.toolCalls || [];
    const running = steps.find((step) => step.status === 'running');
    parts.tools.label.textContent = running
      ? '正在调用 ' + running.name + '…'
      : '已执行 ' + steps.length + ' 次工具调用';

    const injectCount = (message.prompts || []).length + (message.contexts || []).length;
    parts.inject.label.textContent = '提示词与历史消息注入 · ' + injectCount + ' 项';
  }

  function toolCost(step) {
    if (step.status === 'running') {
      return '执行中 · ' + nowSeconds(step.startedAt);
    }
    if (typeof step.durationMs === 'number') {
      return (step.durationMs / 1000).toFixed(1) + 's';
    }
    if (step.finishedAt) {
      return (Math.max(0, step.finishedAt - step.startedAt) / 1000).toFixed(1) + 's';
    }
    return '';
  }

  async function copyText(messageId, button) {
    const message = currentMessages().find((item) => item.id === messageId);
    if (!message) return;
    try {
      await navigator.clipboard.writeText(message.text || '');
      if (button) {
        button.textContent = '已复制';
        button.classList.add('is-copied');
        window.setTimeout(() => {
          button.textContent = '复制回答';
          button.classList.remove('is-copied');
        }, 1600);
      }
    } catch {
      showError('复制失败，请手动选择文字复制');
    }
  }

  // ========== Markdown 渲染（先转义再渲染，链接仅允许 http/https 与站内相对路径） ==========

  function escapeHtml(text) {
    return String(text).replace(/[&<>"']/g, (ch) => ({
      '&': '&amp;',
      '<': '&lt;',
      '>': '&gt;',
      '"': '&quot;',
      "'": '&#39;',
    })[ch]);
  }

  function renderMarkdown(source) {
    if (!source) return '';
    const lines = String(source).replace(/\r\n?/g, '\n').split('\n');
    const blocks = [];
    let i = 0;
    while (i < lines.length) {
      const line = lines[i];
      if (!line.trim()) {
        i += 1;
        continue;
      }
      const fence = line.match(/^\s*```(\w*)\s*$/);
      if (fence) {
        const buffer = [];
        i += 1;
        while (i < lines.length && !/^\s*```\s*$/.test(lines[i])) {
          buffer.push(lines[i]);
          i += 1;
        }
        i += 1;
        blocks.push('<pre><code>' + escapeHtml(buffer.join('\n')) + '</code></pre>');
        continue;
      }
      const heading = line.match(/^(#{1,4})\s+(.*)$/);
      if (heading) {
        const level = heading[1].length;
        blocks.push('<h' + level + '>' + renderInline(heading[2]) + '</h' + level + '>');
        i += 1;
        continue;
      }
      if (/^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(line)) {
        blocks.push('<hr />');
        i += 1;
        continue;
      }
      if (line.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
        const table = [];
        const header = splitRow(line);
        i += 2;
        while (i < lines.length && lines[i].includes('|') && lines[i].trim()) {
          table.push(splitRow(lines[i]));
          i += 1;
        }
        blocks.push(renderTable(header, table));
        continue;
      }
      if (/^\s*>\s?/.test(line)) {
        const buffer = [];
        while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
          buffer.push(lines[i].replace(/^\s*>\s?/, ''));
          i += 1;
        }
        blocks.push('<blockquote>' + buffer.map(renderInline).join('<br />') + '</blockquote>');
        continue;
      }
      if (/^\s*([-*+]|\d+\.)\s+/.test(line)) {
        const ordered = /^\s*\d+\.\s+/.test(line);
        const items = [];
        while (i < lines.length && /^\s*([-*+]|\d+\.)\s+/.test(lines[i])) {
          items.push(lines[i].replace(/^\s*([-*+]|\d+\.)\s+/, ''));
          i += 1;
        }
        const tag = ordered ? 'ol' : 'ul';
        blocks.push(
          '<' + tag + '>' + items.map((item) => '<li>' + renderInline(item) + '</li>').join('') + '</' + tag + '>'
        );
        continue;
      }
      const paragraph = [];
      while (i < lines.length && lines[i].trim() && !isBlockStart(lines[i])) {
        paragraph.push(lines[i]);
        i += 1;
      }
      blocks.push('<p>' + paragraph.map(renderInline).join('<br />') + '</p>');
    }
    return blocks.join('');
  }

  function isBlockStart(line) {
    return (
      /^\s*```/.test(line) ||
      /^#{1,4}\s+/.test(line) ||
      /^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(line) ||
      /^\s*>\s?/.test(line) ||
      /^\s*([-*+]|\d+\.)\s+/.test(line)
    );
  }

  function isTableSeparator(line) {
    return /^\s*\|?\s*:?-{1,}:?\s*(\|\s*:?-{1,}:?\s*)+\|?\s*$/.test(line);
  }

  function splitRow(line) {
    return line
      .trim()
      .replace(/^\|/, '')
      .replace(/\|$/, '')
      .split('|')
      .map((cell) => cell.trim());
  }

  function renderTable(header, rows) {
    const head = '<thead><tr>' + header.map((cell) => '<th>' + renderInline(cell) + '</th>').join('') + '</tr></thead>';
    const body = rows
      .map((row) => '<tr>' + row.map((cell) => '<td>' + renderInline(cell) + '</td>').join('') + '</tr>')
      .join('');
    return '<div class="table-scroll"><table>' + head + '<tbody>' + body + '</tbody></table></div>';
  }

  function renderInline(text) {
    const codes = [];
    let out = escapeHtml(text);
    // 行内代码优先提取，避免其中的 * _ 被当作强调语法。
    out = out.replace(/`([^`]+)`/g, (_, code) => {
      codes.push(code);
      return '\u0000' + (codes.length - 1) + '\u0000';
    });
    out = out.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (match, label, url) =>
      isSafeUrl(url)
        ? '<a href="' + url + '" target="_blank" rel="noopener noreferrer">' + label + '</a>'
        : match
    );
    out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    out = out.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>');
    out = out.replace(/~~([^~]+)~~/g, '<del>$1</del>');
    out = out.replace(/\u0000(\d+)\u0000/g, (_, index) => '<code>' + codes[Number(index)] + '</code>');
    return out;
  }

  function isSafeUrl(url) {
    return /^https?:\/\//i.test(url) || url.startsWith('/');
  }

  // ========== 交互：会话切换 / 新建 / 删除 ==========

  async function selectSession(sessionId) {
    if (state.activeSessionId === sessionId) {
      closeSidebar();
      return;
    }
    revokeAuthBlobUrls();
    state.activeSessionId = sessionId;
    rememberSession(sessionId);
    closeSidebar();
    state.follow = true;
    renderSessions();
    renderTitle();

    if (!state.messagesBySession[sessionId]) {
      state.messagesBySession[sessionId] = [];
      try {
        await loadMessages(sessionId);
      } catch (error) {
        showError('历史消息加载失败：' + (error.message || error));
      }
    }
    await loadPermissionLevel(sessionId);
    renderThread(true);
    updateComposer();

    // 会话仍有活跃 run 时自动接回实时流。
    const session = findSession(sessionId);
    if (session && session.activeRunId && !state.streams.has(sessionId)) {
      attachRun(sessionId, session.activeRunId);
    }
  }

  function startNewChat() {
    if (state.activeSessionId && state.streams.has(state.activeSessionId)) {
      showError('当前会话仍在生成中，请先停止或等待完成');
      return;
    }
    revokeAuthBlobUrls();
    state.activeSessionId = null;
    rememberSession(null);
    closeSidebar();
    renderSessions();
    renderTitle();
    renderThread(true);
    // 新会话回到默认档位；用户之后的选择会在首次发送时应用。
    state.pendingPermissionLevel = null;
    applyPermissionLevel('ask');
    updateComposer();
    el.input.focus();
  }

  function openDeleteModal(session) {
    state.pendingDelete = session;
    el.deleteDesc.textContent =
      '确定删除对话「' + sessionTitle(session) + '」吗？删除后会话消息与运行记录将一并清理，无法恢复。';
    if (!el.deleteModal.open) el.deleteModal.showModal();
  }

  function closeDeleteModal() {
    state.pendingDelete = null;
    if (el.deleteModal.open) el.deleteModal.close();
  }

  async function confirmDelete() {
    const session = state.pendingDelete;
    if (!session) return;
    el.deleteConfirm.disabled = true;
    try {
      const stream = state.streams.get(session.sessionId);
      if (stream) stream.controller.abort();
      await api('/api/chat/sessions/' + encodeURIComponent(session.sessionId), { method: 'DELETE' });
      state.sessions = state.sessions.filter((item) => item.sessionId !== session.sessionId);
      delete state.messagesBySession[session.sessionId];
      state.streams.delete(session.sessionId);
      state.failedSessions.delete(session.sessionId);
      if (state.activeSessionId === session.sessionId) {
        state.activeSessionId = null;
        rememberSession(null);
      }
      closeDeleteModal();
      renderSessions();
      renderTitle();
      renderThread(true);
      updateComposer();
    } catch (error) {
      closeDeleteModal();
      showError('删除失败：' + (error.message || error));
    } finally {
      el.deleteConfirm.disabled = false;
    }
  }

  // ========== 附件：上传 / 缩略图 / 粘贴 / 拖拽 ==========

  function isImageAttachment(item) {
    return !!item && typeof item.mediaType === 'string' && item.mediaType.toLowerCase().startsWith('image/');
  }

  function formatSize(bytes) {
    const value = Number(bytes || 0);
    if (value < 1024) return value + ' B';
    if (value < 1024 * 1024) return (value / 1024).toFixed(1) + ' KB';
    return (value / 1024 / 1024).toFixed(1) + ' MB';
  }

  /** 取文件名后缀作为文件卡片标识。 */
  function extensionOf(name) {
    const matched = /\.([A-Za-z0-9]{1,6})$/.exec(name || '');
    return matched ? matched[1].toLowerCase() : 'file';
  }

  /** 取走输入区附件（发送时调用）并清空缩略图区。 */
  function takePendingAttachments() {
    const items = state.pendingAttachments;
    state.pendingAttachments = [];
    renderAttachments();
    return items;
  }

  /** 把附件放回输入区（发送失败或取消发送时调用）。 */
  function restorePendingAttachments(items) {
    if (!items || !items.length) return;
    const existing = new Set(state.pendingAttachments.map((item) => item.id));
    for (const item of items) {
      if (!existing.has(item.id)) state.pendingAttachments.push(item);
    }
    renderAttachments();
  }

  /** 上传一批文件并加入输入区附件列表（逐个上传，便于单独报错）。 */
  async function uploadFiles(files) {
    const list = Array.from(files || []).filter(Boolean);
    if (!list.length) return;
    const room = MAX_ATTACHMENTS - state.pendingAttachments.length;
    if (room <= 0) {
      showError('最多只能添加 ' + MAX_ATTACHMENTS + ' 个附件');
      return;
    }
    if (list.length > room) {
      showError('超出数量上限，仅添加前 ' + room + ' 个附件');
    }
    for (const file of list.slice(0, room)) {
      if (file.size > MAX_ATTACHMENT_BYTES) {
        showError('「' + file.name + '」超过 ' + formatSize(MAX_ATTACHMENT_BYTES) + ' 上限');
        continue;
      }
      await uploadOne(file);
    }
  }

  /** 上传单个文件：先插入本地预览占位，成功后替换为服务端引用。 */
  async function uploadOne(file) {
    const placeholder = {
      id: 'uploading-' + uid(),
      name: file.name,
      mediaType: file.type || 'application/octet-stream',
      size: file.size,
      url: '',
      previewUrl: typeof URL.createObjectURL === 'function' ? URL.createObjectURL(file) : '',
      uploading: true,
    };
    state.pendingAttachments.push(placeholder);
    renderAttachments();
    try {
      const form = new FormData();
      form.append('file', file, file.name);
      const query = state.activeSessionId
        ? '?sessionId=' + encodeURIComponent(state.activeSessionId)
        : '';
      const response = await fetch('/api/chat/attachments' + query, {
        method: 'POST',
        headers: authHeaders(),
        body: form,
      });
      if (response.status === 401) {
        openApiKeyModal();
        throw buildError('AUTH_REQUIRED', '需要身份凭据，请填写 API Key', 401);
      }
      if (!response.ok) {
        let message = '上传失败：' + response.status;
        try {
          const body = await response.json();
          message = (body && body.message) || message;
        } catch {
          // 非 JSON 错误体忽略
        }
        throw new Error(message);
      }
      const ref = await response.json();
      const index = state.pendingAttachments.indexOf(placeholder);
      if (index >= 0) {
        state.pendingAttachments[index] = {
          id: ref.id,
          name: ref.name,
          mediaType: ref.mediaType,
          size: ref.size,
          url: ref.url,
          // 缩略图继续使用本地对象地址，避免依赖鉴权头。
          previewUrl: placeholder.previewUrl,
        };
      } else if (placeholder.previewUrl) {
        URL.revokeObjectURL(placeholder.previewUrl);
      }
    } catch (error) {
      const index = state.pendingAttachments.indexOf(placeholder);
      if (index >= 0) state.pendingAttachments.splice(index, 1);
      if (placeholder.previewUrl) URL.revokeObjectURL(placeholder.previewUrl);
      showError('上传「' + file.name + '」失败：' + (error.message || error));
    }
    renderAttachments();
    updateComposer();
  }

  /** 渲染输入区上方的附件缩略图。 */
  function renderAttachments() {
    const items = state.pendingAttachments;
    el.attachments.textContent = '';
    el.attachments.hidden = items.length === 0;
    for (const item of items) {
      const node = createElement('div', 'attachment' + (item.uploading ? ' is-uploading' : ''));
      if (isImageAttachment(item) && item.previewUrl) {
        const thumb = createElement('img', 'attachment-thumb');
        thumb.src = item.previewUrl;
        thumb.alt = item.name;
        node.append(thumb);
      } else {
        node.append(createElement('div', 'attachment-file', extensionOf(item.name)));
      }
      const meta = createElement('div', 'attachment-meta');
      meta.append(createElement('div', 'attachment-name', item.name));
      meta.append(
        createElement(
          'div',
          'attachment-size',
          (item.uploading ? '上传中… · ' : '') + formatSize(item.size)
        )
      );
      node.append(meta);
      const remove = createElement('button', 'attachment-remove', '×');
      remove.type = 'button';
      remove.title = '移除附件';
      remove.setAttribute('aria-label', '移除附件 ' + item.name);
      remove.addEventListener('click', () => removeAttachment(item));
      node.append(remove);
      el.attachments.append(node);
    }
  }

  /** 移除输入区附件；已上传成功的顺便删除服务端文件，避免孤儿附件。 */
  function removeAttachment(item) {
    const index = state.pendingAttachments.indexOf(item);
    if (index >= 0) state.pendingAttachments.splice(index, 1);
    if (item.previewUrl) URL.revokeObjectURL(item.previewUrl);
    if (item.id && !String(item.id).startsWith('uploading-')) {
      api('/api/chat/attachments/' + encodeURIComponent(item.id), { method: 'DELETE' }).catch(() => {
        // 删除失败不影响本地移除
      });
    }
    renderAttachments();
    updateComposer();
  }

  /** 渲染消息气泡中的附件：图片直接展示，其余显示为文件链接。 */
  function renderMessageAttachments(container, items) {
    container.textContent = '';
    for (const item of items || []) {
      const source = item.previewUrl || item.url;
      if (isImageAttachment(item) && source) {
        const image = createElement('img', 'msg-attachment-img');
        image.alt = item.name || '图片';
        image.loading = 'lazy';
        container.append(image);
        if (!item.previewUrl && state.apiKey && String(source).startsWith('/api/chat/attachments/')) {
          loadAuthenticatedImage(image, source).catch(() => {
            image.alt = (image.alt || '图片') + '（加载失败）';
          });
        } else {
          image.src = source;
        }
      } else {
        const link = createElement(
          'a',
          'msg-attachment-file',
          (item.name || '附件') + ' · ' + formatSize(item.size)
        );
        if (item.url) {
          link.href = item.url;
          link.target = '_blank';
          link.rel = 'noopener';
        }
        container.append(link);
      }
    }
  }

  /** 从粘贴事件中提取文件（图片、截图、复制的文件）。 */
  function clipboardFiles(event) {
    const data = event.clipboardData;
    if (!data) return [];
    const files = [];
    if (data.items) {
      for (const item of data.items) {
        if (item.kind !== 'file') continue;
        const file = item.getAsFile();
        if (file) files.push(file);
      }
    }
    if (!files.length && data.files) {
      for (const file of data.files) files.push(file);
    }
    return files;
  }

  /** 拖拽事件是否携带文件。 */
  function isFileDrag(event) {
    const types = event.dataTransfer && event.dataTransfer.types;
    return !!types && Array.from(types).indexOf('Files') >= 0;
  }

  // ========== 交互：输入区 / 滚动 / 主题 / 弹窗 ==========

  function updateComposer() {
    const sessionId = state.activeSessionId;
    const streaming = !!sessionId && state.streams.has(sessionId);
    const queue = (sessionId && state.queued[sessionId]) || [];
    el.stop.hidden = !streaming;
    // 流式期间仍可提交：默认进入排队，另提供「中断并发送」立即插话。
    const hasContent = !!el.input.value.trim() || state.pendingAttachments.length > 0;
    el.send.hidden = false;
    el.send.disabled = !hasContent;
    el.interrupt.hidden = !streaming;
    el.interrupt.disabled = !hasContent;
    el.queueHint.hidden = queue.length === 0;
    el.queueHint.textContent = queue.length
      ? '已排队 ' + queue.length + ' 条消息，当前回答结束后自动发送'
      : '';
    // 档位在下一次 run 生效：流式期间禁止切换，避免与正在执行的 run 状态不一致。
    if (el.permissionLevel) {
      el.permissionLevel.disabled = streaming;
    }
    renderTokens();
  }

  function autoGrow() {
    el.input.style.height = 'auto';
    el.input.style.height = Math.min(el.input.scrollHeight, 180) + 'px';
  }

  function scrollToBottom(force) {
    if (force) {
      el.scroll.scrollTop = el.scroll.scrollHeight;
      return;
    }
    el.scroll.scrollTop = el.scroll.scrollHeight;
  }

  function showError(text) {
    el.errorText.textContent = text;
    el.error.hidden = false;
  }

  function hideError() {
    el.error.hidden = true;
    el.errorText.textContent = '';
  }

  function openSidebar() {
    el.sidebar.classList.add('is-open');
    el.backdrop.hidden = false;
    el.mobileToggle.setAttribute('aria-expanded', 'true');
    if (el.main) el.main.inert = true;
    el.newChat.focus({ preventScroll: true });
  }

  function closeSidebar() {
    const wasOpen = el.sidebar.classList.contains('is-open');
    el.sidebar.classList.remove('is-open');
    el.backdrop.hidden = true;
    el.mobileToggle.setAttribute('aria-expanded', 'false');
    if (el.main) el.main.inert = false;
    if (wasOpen && window.matchMedia('(max-width: 860px)').matches) {
      el.mobileToggle.focus({ preventScroll: true });
    }
  }

  function openApiKeyModal() {
    el.apiKeyInput.value = state.apiKey;
    if (!el.apiKeyModal.open) el.apiKeyModal.showModal();
    el.apiKeyInput.focus();
  }

  function closeApiKeyModal() {
    if (el.apiKeyModal.open) el.apiKeyModal.close();
  }

  function saveApiKey() {
    state.apiKey = el.apiKeyInput.value.trim();
    try {
      if (state.apiKey) localStorage.setItem(STORAGE_API_KEY, state.apiKey);
      else localStorage.removeItem(STORAGE_API_KEY);
    } catch {
      // 忽略存储异常
    }
    closeApiKeyModal();
    initialize();
  }

  // ========== 事件绑定 ==========

  function bindEvents() {
    el.composer.addEventListener('submit', (event) => {
      event.preventDefault();
      send();
    });
    el.input.addEventListener('input', () => {
      autoGrow();
      updateComposer();
    });
    el.input.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        send();
      }
    });
    // 附件：按钮选择文件
    el.attachBtn.addEventListener('click', () => el.fileInput.click());
    if (el.permissionLevel) {
      el.permissionLevel.addEventListener('change', () => {
        changePermissionLevel(el.permissionLevel.value);
      });
    }
    el.fileInput.addEventListener('change', () => {
      const files = el.fileInput.files;
      if (files && files.length) {
        uploadFiles(files).catch((error) => showError('上传失败：' + (error.message || error)));
      }
      el.fileInput.value = '';
    });
    // 附件：粘贴图片或文件（同时含文本时保留默认粘贴行为）
    el.composer.addEventListener('paste', (event) => {
      const files = clipboardFiles(event);
      if (!files.length) return;
      const text = event.clipboardData ? event.clipboardData.getData('text/plain') : '';
      if (!text) event.preventDefault();
      uploadFiles(files).catch((error) => showError('粘贴上传失败：' + (error.message || error)));
    });
    // 附件：拖拽到对话框
    let dragDepth = 0;
    el.composerWrap.addEventListener('dragenter', (event) => {
      if (!isFileDrag(event)) return;
      event.preventDefault();
      dragDepth += 1;
      el.composerWrap.classList.add('is-dragover');
      el.dropHint.hidden = false;
    });
    el.composerWrap.addEventListener('dragover', (event) => {
      if (!isFileDrag(event)) return;
      event.preventDefault();
      if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy';
    });
    el.composerWrap.addEventListener('dragleave', () => {
      dragDepth = Math.max(0, dragDepth - 1);
      if (dragDepth === 0) {
        el.composerWrap.classList.remove('is-dragover');
        el.dropHint.hidden = true;
      }
    });
    el.composerWrap.addEventListener('drop', (event) => {
      if (!isFileDrag(event)) return;
      event.preventDefault();
      dragDepth = 0;
      el.composerWrap.classList.remove('is-dragover');
      el.dropHint.hidden = true;
      const files = event.dataTransfer ? event.dataTransfer.files : null;
      if (files && files.length) {
        uploadFiles(files).catch((error) => showError('拖拽上传失败：' + (error.message || error)));
      }
    });
    // 阻止浏览器在页面其它区域拖放文件时直接打开文件
    window.addEventListener('dragover', (event) => {
      if (isFileDrag(event)) event.preventDefault();
    });
    window.addEventListener('drop', (event) => {
      if (isFileDrag(event)) event.preventDefault();
    });
    el.stop.addEventListener('click', cancelActive);
    el.interrupt.addEventListener('click', () => {
      interruptAndSend().catch((error) => showError('中断并发送失败：' + (error.message || error)));
    });
    el.newChat.addEventListener('click', startNewChat);
    el.send.addEventListener('click', () => {
      const ripple = document.createElement('span');
      ripple.className = 'ripple';
      ripple.setAttribute('aria-hidden', 'true');
      el.send.append(ripple);
      window.setTimeout(() => ripple.remove(), 620);
    });
    el.search.addEventListener('input', () => {
      state.search = el.search.value;
      renderSessions();
    });
    el.errorClose.addEventListener('click', hideError);
    el.mobileToggle.addEventListener('click', openSidebar);
    el.backdrop.addEventListener('click', closeSidebar);
    document.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && el.sidebar.classList.contains('is-open')) closeSidebar();
    });
    window.addEventListener('resize', () => {
      if (window.innerWidth > 860 && el.sidebar.classList.contains('is-open')) closeSidebar();
    });
    for (const dialog of [el.apiKeyModal, el.deleteModal]) {
      dialog.addEventListener('click', (event) => {
        if (event.target !== dialog) return;
        if (dialog === el.deleteModal) closeDeleteModal();
        else closeApiKeyModal();
      });
    }
    el.deleteModal.addEventListener('close', () => {
      state.pendingDelete = null;
    });
    el.toBottom.addEventListener('click', () => {
      state.follow = true;
      el.toBottom.hidden = true;
      scrollToBottom(true);
    });
    el.scroll.addEventListener('scroll', () => {
      const node = el.scroll;
      const away = node.scrollHeight - node.scrollTop - node.clientHeight > 100;
      state.follow = !away;
      el.toBottom.hidden = !away;
      if (el.main) el.main.classList.toggle('is-scrolled', node.scrollTop > 4);
    });
    el.apiKeySave.addEventListener('click', saveApiKey);
    el.apiKeyCancel.addEventListener('click', closeApiKeyModal);
    el.apiKeyInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') saveApiKey();
    });
    el.deleteCancel.addEventListener('click', closeDeleteModal);
    el.deleteConfirm.addEventListener('click', confirmDelete);
    // 页面关闭时只断开本地读取器，不取消服务端 run。
    window.addEventListener('pagehide', () => {
      state.streams.forEach((stream) => stream.controller.abort());
    });
    // 流式消息的耗时文案定时刷新。
    window.setInterval(refreshElapsed, 200);
  }

  function refreshElapsed() {
    if (!state.activeSessionId) return;
    for (const message of currentMessages()) {
      if (message.role !== 'assistant' || !message.streaming) continue;
      const node = messageElements.get(message.id);
      if (node) updateMessageMeta(node, message);
    }
  }

  // ========== 启动 ==========

  async function initialize() {
    updateComposer();
    renderThread(true);
    await loadMe();
    try {
      await loadSessions();
    } catch (error) {
      showError('会话列表加载失败：' + (error.message || error));
      return;
    }
    let remembered = null;
    try {
      remembered = sessionStorage.getItem(STORAGE_SESSION);
    } catch {
      remembered = null;
    }
    const target =
      state.sessions.find((session) => session.sessionId === remembered) || state.sessions[0];
    if (target) {
      await selectSession(target.sessionId);
    } else {
      renderThread(true);
    }
  }

  bindEvents();
  initialize();
})();
