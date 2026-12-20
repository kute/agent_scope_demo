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
 *
 * SSE 事件：run_started / thinking / content / tool_start / tool_end /
 *          run_completed / run_failed / run_cancelled（后三者为终态）。
 */
(() => {
  'use strict';

  // ========== 常量 ==========

  const STORAGE_API_KEY = 'agentscope.chat.apiKey';
  const STORAGE_THEME = 'agentscope.chat.theme';
  const STORAGE_SESSION = 'agentscope.chat.activeSession';
  const SESSION_PAGE_SIZE = 50;
  const MESSAGE_PAGE_SIZE = 100;
  const MAX_STREAM_RETRIES = 3;
  const RECONNECT_BASE_DELAY_MS = 800;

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
    theme: localStorage.getItem(STORAGE_THEME) || 'light',
    me: null,
    sessions: [],
    activeSessionId: null,
    /** sessionId -> 消息数组 */
    messagesBySession: {},
    /** sessionId -> { runId, controller, assistantId, lastEventId, retries, terminal } */
    streams: new Map(),
    /** 出现过失败终态的会话，用于列表标记 */
    failedSessions: new Set(),
    search: '',
    follow: true,
    pendingDelete: null,
    /** 当前线程渲染对应的会话，用于判断是否需要整体重建 */
    renderedSessionId: undefined,
  };

  /** 消息 id -> DOM 元素，用于流式增量更新。 */
  const messageElements = new Map();

  // ========== DOM ==========

  const $ = (id) => document.getElementById(id);
  const el = {
    sidebar: $('sidebar'),
    backdrop: $('backdrop'),
    sessions: $('sessions'),
    newChat: $('newChat'),
    search: $('search'),
    themeToggle: $('themeToggle'),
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
    input: $('input'),
    send: $('send'),
    stop: $('stop'),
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
        createdAt: item.createdAt,
      }));
  }

  async function createSession() {
    const created = await api('/api/chat/sessions', { method: 'POST' });
    return created.sessionId;
  }

  // ========== 发送与事件流 ==========

  async function send() {
    const text = el.input.value.trim();
    if (!text) return;
    if (state.activeSessionId && state.streams.has(state.activeSessionId)) return;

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
      }
    } catch (error) {
      el.input.value = text;
      showError('创建会话失败：' + (error.message || error));
      return;
    }

    const userMessage = { id: uid(), role: 'user', text, createdAt: Date.now() };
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
        body: { sessionId, input: text, idempotencyKey: uid() },
      });
      startStream(sessionId, created.runId, assistantMessage.id);
    } catch (error) {
      if (error.code === 'RUN_ALREADY_ACTIVE' && error.details && error.details.activeRunId) {
        // 会话已有运行中的任务：撤回乐观插入的消息，改为接上现有 run。
        messages.splice(messages.indexOf(userMessage), 2);
        renderThread(true);
        showError('该会话已有运行中的任务，已为你接上实时输出');
        attachRun(sessionId, error.details.activeRunId);
        return;
      }
      messages.splice(messages.indexOf(assistantMessage), 1);
      messages.push({ id: uid(), role: 'system', text: '发送失败：' + (error.message || error) });
      renderThread(true);
      showError(error.message || String(error));
    }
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
          });
          break;
        case 'tool_end':
          finishToolCall(message, data);
          break;
        default:
          break;
      }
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
      matched = { id: data.toolCallId || uid(), name: data.name || 'tool', startedAt: Date.now() };
      steps.push(matched);
      message.toolCalls = steps;
    }
    const state_ = data.state || 'SUCCESS';
    matched.state = state_;
    matched.status = state_ === 'SUCCESS' || state_ === 'OK' ? 'done' : 'error';
    matched.finishedAt = Date.now();
    if (typeof data.durationMs === 'number') matched.durationMs = data.durationMs;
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
    symbol.innerHTML =
      '<svg viewBox="0 0 24 24" width="26" height="26" fill="none">' +
      '<path d="M12 3a9 9 0 1 0 9 9" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>' +
      '<circle cx="12" cy="12" r="3.2" fill="currentColor"/></svg>';
    wrap.append(
      symbol,
      createElement('h2', '', 'Agent'),
      createElement('p', '', '发送消息开始对话，支持流式输出、思考过程与工具调用展示。')
    );
    return wrap;
  }

  /** 创建消息节点；助手消息的各子区域挂在 node.parts 上便于增量更新。 */
  function buildMessageNode(message) {
    const node = createElement('article', 'message message-' + message.role);
    node.parts = {};
    if (message.role === 'user') {
      const bubble = createElement('div', 'user-bubble');
      node.parts.bubble = bubble;
      node.append(bubble);
    } else if (message.role === 'assistant') {
      const heading = createElement('div', 'answer-heading');
      heading.append(createElement('span', 'agent-avatar', 'A'), createElement('strong', '', 'Agent'));
      const status = createElement('span', '');
      heading.append(status);
      node.parts.status = status;

      const answer = createElement('div', 'answer');
      const thinking = buildPanel('thinking');
      const tools = buildPanel('tools');
      const body = createElement('div', 'markdown-body');
      const actions = createElement('div', 'answer-actions');
      const copy = createElement('button', 'btn btn-text', '复制回答');
      copy.type = 'button';
      copy.addEventListener('click', () => copyText(message.id));
      actions.append(copy);

      answer.append(thinking.panel, tools.panel, body, actions);
      node.parts.thinking = thinking;
      node.parts.tools = tools;
      node.parts.body = body;
      node.parts.actions = actions;
      node.append(heading, answer);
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
    summary.append(createElement('span', 'panel-icon'), label);
    const body = createElement('div', 'panel-body');
    panel.append(summary, body);
    return { panel, label, body };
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
      parts.bubble.textContent = message.text || '';
      return;
    }
    if (message.role === 'system') {
      parts.box.textContent = message.text || '';
      return;
    }
    updateMessageMeta(node, message);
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
        item.append(
          createElement('span', 'tool-state'),
          createElement('span', 'tool-name', step.name),
          createElement('small', '', toolCost(step))
        );
        list.append(item);
      }
      parts.tools.body.append(list);
    }

    parts.body.innerHTML = renderMarkdown(message.text || '');
    if (message.streaming) {
      if (message.text) {
        parts.body.append(createElement('span', 'cursor'));
      } else {
        const working = createElement('span', 'working', '正在整理思路');
        working.append(createElement('span', '', '···'));
        parts.body.append(working);
      }
    }
    parts.actions.hidden = message.streaming || !message.text;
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

  async function copyText(messageId) {
    const message = currentMessages().find((item) => item.id === messageId);
    if (!message) return;
    try {
      await navigator.clipboard.writeText(message.text || '');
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
    state.activeSessionId = null;
    rememberSession(null);
    closeSidebar();
    renderSessions();
    renderTitle();
    renderThread(true);
    updateComposer();
    el.input.focus();
  }

  function openDeleteModal(session) {
    state.pendingDelete = session;
    el.deleteDesc.textContent =
      '确定删除对话「' + sessionTitle(session) + '」吗？删除后会话消息与运行记录将一并清理，无法恢复。';
    el.deleteModal.hidden = false;
  }

  function closeDeleteModal() {
    state.pendingDelete = null;
    el.deleteModal.hidden = true;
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

  // ========== 交互：输入区 / 滚动 / 主题 / 弹窗 ==========

  function updateComposer() {
    const streaming = !!state.activeSessionId && state.streams.has(state.activeSessionId);
    el.stop.hidden = !streaming;
    el.send.hidden = streaming;
    el.send.disabled = !el.input.value.trim() || streaming;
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

  function applyTheme() {
    document.documentElement.setAttribute('data-theme', state.theme);
    el.themeToggle.textContent = state.theme === 'dark' ? '切换到浅色' : '切换到深色';
  }

  function openSidebar() {
    el.sidebar.classList.add('is-open');
    el.backdrop.hidden = false;
  }

  function closeSidebar() {
    el.sidebar.classList.remove('is-open');
    el.backdrop.hidden = true;
  }

  function openApiKeyModal() {
    el.apiKeyInput.value = state.apiKey;
    el.apiKeyModal.hidden = false;
    el.apiKeyInput.focus();
  }

  function closeApiKeyModal() {
    el.apiKeyModal.hidden = true;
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
    el.stop.addEventListener('click', cancelActive);
    el.newChat.addEventListener('click', startNewChat);
    el.search.addEventListener('input', () => {
      state.search = el.search.value;
      renderSessions();
    });
    el.themeToggle.addEventListener('click', () => {
      state.theme = state.theme === 'dark' ? 'light' : 'dark';
      try {
        localStorage.setItem(STORAGE_THEME, state.theme);
      } catch {
        // 忽略存储异常
      }
      applyTheme();
    });
    el.errorClose.addEventListener('click', hideError);
    el.mobileToggle.addEventListener('click', openSidebar);
    el.backdrop.addEventListener('click', closeSidebar);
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
    applyTheme();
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
