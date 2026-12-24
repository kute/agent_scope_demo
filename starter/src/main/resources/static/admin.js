/*
 * 管理后台脚本（零依赖，原生 ES2020）。
 *
 * 接口约定（与后端 org.example.scaffold.controller.admin 对应）：
 *   POST   /api/admin/login                 登录，签发令牌
 *   GET    /api/admin/session               查询后台是否启用与登录态
 *   POST   /api/admin/logout                注销
 *   GET    /api/admin/model/config          模型配置（脱敏）
 *   PUT    /api/admin/model/config          保存并热切换
 *   DELETE /api/admin/model/config          清除数据库配置
 *   POST   /api/admin/model/config/refresh  刷新
 *   GET    /api/admin/agent/config          系统提示词 / 压缩策略 / 工具 / 技能
 *   PUT    /api/admin/agent/config          保存覆盖项
 *   GET    /api/admin/sessions              跨用户会话列表
 *   GET    /api/admin/sessions/{id}/messages 对话历史
 *   DELETE /api/admin/sessions/{id}         删除会话
 *   GET    /api/admin/permissions           权限列表
 *   PUT    /api/admin/permissions           更新权限
 *   GET    /api/admin/audit/logs            读取日志文件
 *   GET    /api/admin/metrics               JVM / run / Micrometer 指标
 */
(() => {
  'use strict';

  const STORAGE_TOKEN = 'agentscope.admin.token';

  const SECTIONS = [
    { id: 'model', title: '模型配置' },
    { id: 'prompt', title: '系统提示词' },
    { id: 'sessions', title: '会话管理' },
    { id: 'history', title: '对话历史' },
    { id: 'permissions', title: '用户权限' },
    { id: 'compaction', title: '压缩策略' },
    { id: 'skills', title: '技能挂载' },
    { id: 'tools', title: '工具设置' },
    { id: 'audit', title: '审计日志' },
    { id: 'metrics', title: '指标监控' },
  ];

  /** 导航图标（内联 SVG，与聊天页保持同一套线性图标语言）。 */
  const SECTION_ICONS = {
    model:
      '<rect x="4" y="4" width="16" height="16" rx="3"/><path d="M9 9h6v6H9z"/><path d="M9 2v2M15 2v2M9 20v2M15 20v2M2 9h2M2 15h2M20 9h2M20 15h2"/>',
    prompt:
      '<path d="M4 5h16v11H9l-5 4V5z"/><path d="M8 9h8M8 12h5"/>',
    sessions:
      '<path d="M8 6h12M8 12h12M8 18h12"/><circle cx="4" cy="6" r="1"/><circle cx="4" cy="12" r="1"/><circle cx="4" cy="18" r="1"/>',
    history:
      '<circle cx="12" cy="12" r="8"/><path d="M12 8v4l3 2"/>',
    permissions:
      '<path d="M12 3l7 3v5c0 4.5-3 8-7 10-4-2-7-5.5-7-10V6l7-3z"/><path d="M9 12l2 2 4-4"/>',
    compaction:
      '<path d="M4 9h16M4 15h16"/><path d="M9 5l3 3 3-3M9 19l3-3 3 3"/>',
    skills:
      '<path d="M12 3l2.2 5.3L20 10l-5.8 1.7L12 17l-2.2-5.3L4 10l5.8-1.7L12 3z"/><path d="M19 16l.8 2 2 .8-2 .8-.8 2-.8-2-2-.8 2-.8.8-2z"/>',
    tools:
      '<path d="M14.5 6.5a4 4 0 0 0-5.4 5.4L4 17l3 3 5.1-5.1a4 4 0 0 0 5.4-5.4l-2.6 2.6-2.4-.6-.6-2.4 2.6-2.6z"/>',
    audit:
      '<path d="M6 3h9l4 4v14H6V3z"/><path d="M15 3v4h4M9 12h7M9 16h7"/>',
    metrics:
      '<path d="M4 19V5M4 19h16"/><path d="M7 15l4-5 3 3 4-6"/>',
  };

  const state = {
    token: sessionStorage.getItem(STORAGE_TOKEN) || '',
    section: 'model',
    agentConfig: null,
    sessions: [],
    selectedSession: null,
  };

  const $ = (id) => document.getElementById(id);
  const el = {
    login: $('login'),
    loginForm: $('loginForm'),
    loginDesc: $('loginDesc'),
    loginError: $('loginError'),
    password: $('password'),
    admin: $('admin'),
    navList: $('navList'),
    sectionTitle: $('sectionTitle'),
    sectionBody: $('sectionBody'),
    toast: $('toast'),
    refresh: $('refresh'),
    logout: $('logout'),
  };

  // ========== 工具 ==========

  function createElement(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  function toast(message, isError) {
    el.toast.textContent = message;
    el.toast.classList.toggle('is-error', !!isError);
    el.toast.hidden = false;
    el.toast.classList.remove('is-pop');
    void el.toast.offsetWidth;
    el.toast.classList.add('is-pop');
    window.clearTimeout(toast.timer);
    toast.timer = window.setTimeout(() => {
      el.toast.hidden = true;
    }, 2600);
  }

  function formatTime(ms) {
    if (!ms) return '-';
    const date = new Date(Number(ms));
    return date.toLocaleString('zh-CN', { hour12: false });
  }

  function formatBytes(bytes) {
    const value = Number(bytes || 0);
    if (value < 1024) return value + ' B';
    if (value < 1024 * 1024) return (value / 1024).toFixed(1) + ' KB';
    return (value / 1024 / 1024).toFixed(1) + ' MB';
  }

  // ========== HTTP ==========

  async function api(path, options) {
    const opts = options || {};
    const headers = { Accept: 'application/json', 'X-Admin-Token': state.token };
    if (opts.body) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, {
      method: opts.method || 'GET',
      headers,
      body: opts.body ? JSON.stringify(opts.body) : undefined,
    });
    if (response.status === 401) {
      showLogin('登录已失效，请重新登录');
      throw new Error('UNAUTHORIZED');
    }
    if (response.status === 403) {
      showLogin('管理后台未配置密码（demo.admin.password），后台不可用');
      throw new Error('FORBIDDEN');
    }
    if (!response.ok) {
      let message = 'HTTP ' + response.status;
      try {
        const body = await response.json();
        if (body && body.message) message = body.message;
      } catch {
        // 非 JSON 错误体忽略
      }
      throw new Error(message);
    }
    if (response.status === 204) return null;
    return response.json();
  }

  // ========== 登录 ==========

  function showLogin(message) {
    el.admin.hidden = true;
    el.login.hidden = false;
    el.loginError.hidden = !message;
    el.loginError.textContent = message || '';
    el.password.value = '';
    el.password.focus();
  }

  function showAdmin() {
    el.login.hidden = true;
    el.admin.hidden = false;
    renderNav();
    renderSection();
  }

  async function login(event) {
    event.preventDefault();
    el.loginError.hidden = true;
    try {
      const response = await fetch('/api/admin/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify({ password: el.password.value }),
      });
      if (response.status === 403) {
        showLogin('管理后台未配置密码（demo.admin.password），后台不可用');
        return;
      }
      if (!response.ok) {
        showLogin('密码错误，请重试');
        return;
      }
      const body = await response.json();
      state.token = body.token;
      sessionStorage.setItem(STORAGE_TOKEN, state.token);
      showAdmin();
    } catch (error) {
      showLogin('登录失败：' + (error.message || error));
    }
  }

  async function logout() {
    try {
      await api('/api/admin/logout', { method: 'POST' });
    } catch {
      // 令牌已失效时忽略
    }
    state.token = '';
    sessionStorage.removeItem(STORAGE_TOKEN);
    showLogin('');
  }

  // ========== 导航与渲染 ==========

  function renderNav() {
    el.navList.textContent = '';
    for (const section of SECTIONS) {
      const active = section.id === state.section;
      const button = createElement('button', 'nav-item' + (active ? ' is-active' : ''));
      button.type = 'button';
      button.dataset.section = section.id;
      if (active) button.setAttribute('aria-current', 'page');
      const icon = createElement('span', 'nav-icon');
      icon.setAttribute('aria-hidden', 'true');
      icon.innerHTML =
        '<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" ' +
        'stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">' +
        (SECTION_ICONS[section.id] || '') +
        '</svg>';
      button.append(icon, createElement('span', 'nav-label', section.title));
      button.addEventListener('click', () => {
        state.section = section.id;
        renderNav();
        renderSection();
        window.scrollTo({ top: 0 });
      });
      el.navList.append(button);
      if (active && el.navList.scrollWidth > el.navList.clientWidth) {
        const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        button.scrollIntoView({ inline: 'center', block: 'nearest', behavior: reduce ? 'auto' : 'smooth' });
      }
    }
  }

  async function renderSection() {
    const section = SECTIONS.find((item) => item.id === state.section) || SECTIONS[0];
    el.sectionTitle.textContent = section.title;
    el.sectionBody.textContent = '';
    el.sectionBody.setAttribute('aria-busy', 'true');
    el.sectionBody.append(createElement('p', 'empty is-loading', '加载中…'));
    try {
      await RENDERERS[section.id](el.sectionBody);
    } catch (error) {
      if (error.message === 'UNAUTHORIZED' || error.message === 'FORBIDDEN') return;
      el.sectionBody.textContent = '';
      el.sectionBody.append(createElement('p', 'empty', '加载失败：' + (error.message || error)));
    } finally {
      el.sectionBody.removeAttribute('aria-busy');
    }
  }

  function card(title, desc) {
    const node = createElement('div', 'card');
    node.append(createElement('h3', '', title));
    if (desc) node.append(createElement('p', 'card-desc', desc));
    return node;
  }

  function field(label, input, hint) {
    const wrap = createElement('div', 'field');
    const tag = createElement('label', '', label);
    wrap.append(tag, input);
    if (hint) wrap.append(createElement('span', 'hint', hint));
    return wrap;
  }

  function input(type, value, placeholder) {
    const node = createElement('input');
    node.type = type;
    if (value !== undefined && value !== null) node.value = value;
    if (placeholder) node.placeholder = placeholder;
    return node;
  }

  function textarea(value) {
    const node = createElement('textarea');
    node.value = value || '';
    return node;
  }

  function actions(buttons) {
    const row = createElement('div', 'actions');
    for (const [label, handler, kind] of buttons) {
      const button = createElement('button', 'btn ' + (kind || 'btn-default'), label);
      button.type = 'button';
      button.addEventListener('click', () => {
        Promise.resolve(handler()).catch((error) => toast(error.message || String(error), true));
      });
      row.append(button);
    }
    return row;
  }

  // ========== 各模块渲染 ==========

  const RENDERERS = {
    async model(body) {
      const config = await api('/api/admin/model/config');
      body.textContent = '';
      const box = card('当前生效配置', 'API Key 仅返回脱敏值；保存后立即热切换模型，无需重启。');
      const grid = createElement('div', 'form-grid');
      const provider = input('text', config.provider, 'dashscope / openai');
      const modelName = input('text', config.modelName, '模型名');
      const baseUrl = input('text', config.baseUrl, 'https://...');
      const apiKey = input('password', '', '留空表示不修改');
      const stream = createElement('input');
      stream.type = 'checkbox';
      stream.checked = !!config.stream;
      const streamWrap = createElement('label', 'checkbox');
      streamWrap.append(stream, document.createTextNode('启用流式输出'));
      grid.append(
        field('提供方 provider', provider),
        field('模型名 modelName', modelName),
        field('接口地址 baseUrl', baseUrl, 'openai 兼容网关必填'),
        field('API Key', apiKey, '当前：' + (config.maskedApiKey || '未配置')),
        field('流式', streamWrap)
      );
      box.append(grid);
      box.append(
        actions([
          [
            '保存并热切换',
            async () => {
              await api('/api/admin/model/config', {
                method: 'PUT',
                body: {
                  provider: provider.value.trim(),
                  modelName: modelName.value.trim(),
                  baseUrl: baseUrl.value.trim(),
                  apiKey: apiKey.value,
                  clearApiKey: false,
                  stream: stream.checked,
                  updatedBy: 'admin',
                },
              });
              toast('已保存并切换模型');
              renderSection();
            },
            'btn-primary',
          ],
          [
            '清除数据库配置',
            async () => {
              await api('/api/admin/model/config', { method: 'DELETE' });
              toast('已回退到 demo.model.* 配置');
              renderSection();
            },
          ],
          [
            '刷新',
            async () => {
              await api('/api/admin/model/config/refresh', { method: 'POST' });
              toast('已刷新');
              renderSection();
            },
          ],
        ])
      );
      body.append(box);

      const status = card('状态');
      const stat = createElement('div', 'stat-grid');
      const items = [
        ['生效状态', config.active ? '在线' : '离线'],
        ['配置来源', config.source],
        ['流式', config.stream ? '是' : '否'],
      ];
      for (const [label, value] of items) {
        const node = createElement('div', 'stat');
        node.append(createElement('small', '', label), createElement('strong', '', String(value ?? '-')));
        stat.append(node);
      }
      status.append(stat);
      body.append(status);
    },

    async prompt(body) {
      const config = await ensureAgentConfig();
      body.textContent = '';
      const box = card(
        '系统提示词',
        '保存后下一次 run 生效；清空内容后保存表示删除覆盖并回退到 demo.agent.system-prompt。'
      );
      const editor = textarea(config.systemPrompt);
      editor.style.minHeight = '260px';
      box.append(editor);
      box.append(
        actions([
          [
            '保存',
            async () => {
              await saveAgentConfig({ systemPrompt: editor.value });
              toast('已保存系统提示词');
            },
            'btn-primary',
          ],
          [
            '恢复默认',
            async () => {
              editor.value = config.defaultSystemPrompt || '';
              await saveAgentConfig({ systemPrompt: '' });
              toast('已恢复默认提示词');
              renderSection();
            },
          ],
        ])
      );
      body.append(box);
      const info = card('当前来源');
      info.append(
        createElement(
          'p',
          'card-desc',
          config.systemPromptOverridden ? '当前使用管理后台覆盖值。' : '当前使用配置文件默认值。'
        )
      );
      body.append(info);
    },

    async sessions(body) {
      const rows = await api('/api/admin/sessions?limit=100');
      state.sessions = rows || [];
      body.textContent = '';
      const box = card('会话列表', '跨用户视角；删除会同时清理该会话的消息与 run 记录。');
      if (!state.sessions.length) {
        box.append(createElement('p', 'empty', '暂无会话'));
        body.append(box);
        return;
      }
      const table = createElement('table', 'table');
      const head = createElement('tr');
      for (const title of ['会话', '用户', 'run 数', '活跃', '最近活跃', '操作']) {
        head.append(createElement('th', '', title));
      }
      table.append(head);
      for (const row of state.sessions) {
        const tr = createElement('tr');
        tr.append(createElement('td', 'mono', row.sessionId));
        tr.append(createElement('td', '', row.userId || '-'));
        tr.append(createElement('td', '', String(row.runCount)));
        tr.append(createElement('td', '', String(row.activeCount)));
        tr.append(createElement('td', '', formatTime(row.lastActiveAt)));
        const cell = createElement('td');
        const view = createElement('button', 'btn btn-text', '查看历史');
        view.type = 'button';
        view.addEventListener('click', () => {
          state.selectedSession = row.sessionId;
          state.section = 'history';
          renderNav();
          renderSection();
          window.scrollTo({ top: 0 });
        });
        const remove = createElement('button', 'btn btn-danger', '删除');
        remove.type = 'button';
        remove.addEventListener('click', () => {
          if (!window.confirm('确定删除会话 ' + row.sessionId + ' 吗？')) return;
          api('/api/admin/sessions/' + encodeURIComponent(row.sessionId), { method: 'DELETE' })
            .then(() => {
              toast('已删除会话');
              renderSection();
            })
            .catch((error) => toast(error.message || String(error), true));
        });
        cell.append(view, remove);
        tr.append(cell);
        table.append(tr);
      }
      box.append(table);
      body.append(box);
    },

    async history(body) {
      if (!state.sessions.length) {
        state.sessions = (await api('/api/admin/sessions?limit=100')) || [];
      }
      body.textContent = '';
      const box = card('对话历史', '选择会话后展示正序消息；正文由服务端解密后返回。');
      const select = createElement('select');
      const placeholder = createElement('option', '', '请选择会话');
      placeholder.value = '';
      select.append(placeholder);
      for (const row of state.sessions) {
        const option = createElement('option', '', row.sessionId + '（' + (row.userId || '-') + '）');
        option.value = row.sessionId;
        if (row.sessionId === state.selectedSession) option.selected = true;
        select.append(option);
      }
      box.append(field('会话', select));
      const list = createElement('div', 'message-list');
      box.append(list);
      body.append(box);

      const load = async (sessionId) => {
        list.textContent = '';
        if (!sessionId) {
          list.append(createElement('p', 'empty', '未选择会话'));
          return;
        }
        const messages = (await api('/api/admin/sessions/' + encodeURIComponent(sessionId) + '/messages?limit=200')) || [];
        if (!messages.length) {
          list.append(createElement('p', 'empty', '该会话暂无消息'));
          return;
        }
        for (const message of messages) {
          const item = createElement('div', 'message-item');
          const meta = createElement('div', 'meta');
          meta.append(
            createElement('span', 'role', message.role),
            createElement('span', '', formatTime(message.createdAt)),
            createElement('span', 'mono', message.runId || '')
          );
          item.append(meta, createElement('div', 'text', message.content || ''));
          list.append(item);
        }
      };

      select.addEventListener('change', () => {
        state.selectedSession = select.value;
        load(select.value).catch((error) => toast(error.message || String(error), true));
      });
      await load(state.selectedSession);
    },

    async permissions(body) {
      const rows = (await api('/api/admin/permissions?limit=100')) || [];
      body.textContent = '';
      const box = card('用户权限', '权限模式与权限数据按「用户 + 会话」维度保存，修改后立即生效。');
      if (!rows.length) {
        box.append(createElement('p', 'empty', '暂无权限记录'));
        body.append(box);
        return;
      }
      const table = createElement('table', 'table');
      const head = createElement('tr');
      for (const title of ['用户', '会话', '模式', '权限数据', '更新时间', '操作']) {
        head.append(createElement('th', '', title));
      }
      table.append(head);
      for (const row of rows) {
        const tr = createElement('tr');
        tr.append(createElement('td', '', row.userId));
        tr.append(createElement('td', 'mono', row.sessionId));
        const modeSelect = createElement('select');
        for (const mode of ['DEFAULT', 'PLAN', 'AUTO', 'BYPASS']) {
          const option = createElement('option', '', mode);
          option.value = mode;
          if (mode === row.mode) option.selected = true;
          modeSelect.append(option);
        }
        const modeCell = createElement('td');
        modeCell.append(modeSelect);
        tr.append(modeCell);
        const dataCell = createElement('td');
        const dataInput = textarea(row.permissionData);
        dataInput.style.minHeight = '70px';
        dataCell.append(dataInput);
        tr.append(dataCell);
        tr.append(createElement('td', '', formatTime(row.updatedAt)));
        const opCell = createElement('td');
        const save = createElement('button', 'btn btn-primary', '保存');
        save.type = 'button';
        save.addEventListener('click', () => {
          api('/api/admin/permissions', {
            method: 'PUT',
            body: {
              userId: row.userId,
              sessionId: row.sessionId,
              mode: modeSelect.value,
              permissionData: dataInput.value,
            },
          })
            .then(() => toast('已保存权限'))
            .catch((error) => toast(error.message || String(error), true));
        });
        opCell.append(save);
        tr.append(opCell);
        table.append(tr);
      }
      box.append(table);
      body.append(box);
    },

    async compaction(body) {
      const config = await ensureAgentConfig();
      body.textContent = '';
      const box = card('压缩策略', '上下文压缩开关与阈值；保存后下一次 run 生效。');
      const grid = createElement('div', 'form-grid');
      const enabled = createElement('input');
      enabled.type = 'checkbox';
      enabled.checked = !!config.compactionEnabled;
      const enabledWrap = createElement('label', 'checkbox');
      enabledWrap.append(enabled, document.createTextNode('启用上下文压缩'));
      const trigger = input('number', config.triggerMessages);
      const keep = input('number', config.keepMessages);
      grid.append(
        field('压缩开关', enabledWrap),
        field('触发消息数 triggerMessages', trigger, '上下文达到该条数触发压缩'),
        field('保留消息数 keepMessages', keep, '压缩后保留最近若干条原文')
      );
      box.append(grid);
      box.append(
        actions([
          [
            '保存',
            async () => {
              await saveAgentConfig({
                compactionEnabled: enabled.checked,
                triggerMessages: Number(trigger.value),
                keepMessages: Number(keep.value),
              });
              toast('已保存压缩策略');
            },
            'btn-primary',
          ],
        ])
      );
      body.append(box);
    },

    async skills(body) {
      await renderToggleList(body, '内置技能', '取消勾选表示取消挂载，Agent 将看不到该技能。', 'skills');
      body.append(await renderCustomSkills());
    },

    async tools(body) {
      await renderToggleList(body, '内置工具', '取消勾选表示禁用该工具，Agent 每次创建时不再注册。', 'tools');
      body.append(await renderCustomTools());
    },

    async audit(body) {
      body.textContent = '';
      const box = card('审计日志', '直接读取应用日志文件（logs/agent.log），支持关键字过滤。');
      const grid = createElement('div', 'form-grid');
      const keyword = input('text', '', '关键字，例如 [audit] / [token] / runId');
      const lines = input('number', 200);
      grid.append(field('关键字', keyword), field('行数', lines));
      box.append(grid);
      const output = createElement('pre', 'pre');
      box.append(
        actions([
          [
            '查询',
            async () => {
              const query =
                '?lines=' + encodeURIComponent(lines.value || '200') +
                (keyword.value.trim() ? '&keyword=' + encodeURIComponent(keyword.value.trim()) : '');
              const result = await api('/api/admin/audit/logs' + query);
              output.textContent = result.exists
                ? (result.lines.join('\n') || '（无匹配日志行）') +
                  (result.truncated ? '\n\n… 已按行数上限截断' : '')
                : '日志文件不存在：' + result.file;
            },
            'btn-primary',
          ],
        ])
      );
      box.append(output);
      body.append(box);
      const result = await api('/api/admin/audit/logs?lines=200');
      output.textContent = result.exists
        ? result.lines.join('\n') || '（暂无日志）'
        : '日志文件不存在：' + result.file;
    },

    async metrics(body) {
      const metrics = await api('/api/admin/metrics');
      body.textContent = '';
      const jvmCard = card('JVM');
      const jvmGrid = createElement('div', 'stat-grid');
      const jvm = metrics.jvm || {};
      const jvmItems = [
        ['Java 版本', jvm.javaVersion],
        ['运行时长', Math.round((jvm.uptimeMs || 0) / 1000) + ' 秒'],
        ['堆已用', formatBytes(jvm.heapUsedBytes)],
        ['堆上限', formatBytes(jvm.heapMaxBytes)],
        ['线程数', jvm.threads],
      ];
      for (const [label, value] of jvmItems) {
        const node = createElement('div', 'stat');
        node.append(createElement('small', '', label), createElement('strong', '', String(value ?? '-')));
        jvmGrid.append(node);
      }
      jvmCard.append(jvmGrid);
      body.append(jvmCard);

      const runCard = card('运行统计');
      const runGrid = createElement('div', 'stat-grid');
      const run = metrics.run || {};
      const byStatus = run.runsByStatus || {};
      const runItems = [['会话数', run.sessions], ['消息数', run.messages]];
      for (const [status, count] of Object.entries(byStatus)) {
        runItems.push(['run · ' + status, count]);
      }
      for (const [label, value] of runItems) {
        const node = createElement('div', 'stat');
        node.append(createElement('small', '', label), createElement('strong', '', String(value ?? 0)));
        runGrid.append(node);
      }
      runCard.append(runGrid);
      body.append(runCard);

      const meterCard = card('Micrometer 指标', '包含 run 生命周期、队列与执行耗时等计数。');
      const meters = metrics.meters || [];
      if (!meters.length) {
        meterCard.append(createElement('p', 'empty', '暂无指标'));
      } else {
        const table = createElement('table', 'table');
        const head = createElement('tr');
        for (const title of ['指标', '类型', '标签', '数值']) {
          head.append(createElement('th', '', title));
        }
        table.append(head);
        for (const meter of meters) {
          const tr = createElement('tr');
          tr.append(createElement('td', 'mono', meter.name));
          tr.append(createElement('td', '', meter.type));
          const tags = Object.entries(meter.tags || {})
            .map(([key, value]) => key + '=' + value)
            .join(', ');
          tr.append(createElement('td', 'mono', tags));
          tr.append(createElement('td', 'mono', meter.value === null ? '-' : String(meter.value)));
          table.append(tr);
        }
        meterCard.append(table);
      }
      body.append(meterCard);
    },
  };

  /** 读取并缓存 Agent 配置快照。 */
  async function ensureAgentConfig() {
    if (!state.agentConfig) {
      state.agentConfig = await api('/api/admin/agent/config');
    }
    return state.agentConfig;
  }

  /** 保存 Agent 配置覆盖项并刷新缓存。 */
  async function saveAgentConfig(patch) {
    state.agentConfig = await api('/api/admin/agent/config', { method: 'PUT', body: patch });
    return state.agentConfig;
  }

  /** 解析 JSON 文本，失败时抛出可读错误。 */
  function parseJson(text, label, fallback) {
    const raw = (text || '').trim();
    if (!raw) return fallback;
    try {
      return JSON.parse(raw);
    } catch (error) {
      throw new Error(label + ' 不是合法 JSON：' + error.message);
    }
  }

  /** 渲染「自定义 HTTP 工具」卡片：列表 + 新增/编辑表单。 */
  async function renderCustomTools() {
    const tools = (await api('/api/admin/custom-tools')) || [];
    const box = card(
      '自定义工具（数据库）',
      '保存后下一次 run 生效。工具固定为 HTTP 调用型：URL 模板中的 {参数名} 由模型入参填充，' +
        '其余入参在 GET/DELETE 下作为查询参数、POST/PUT/PATCH 下作为 JSON 请求体。'
    );

    if (!tools.length) {
      box.append(createElement('p', 'empty', '暂无自定义工具'));
    } else {
      const table = createElement('table', 'table');
      const head = createElement('tr');
      for (const title of ['名称', '方法', 'URL 模板', '启用', '操作']) {
        head.append(createElement('th', '', title));
      }
      table.append(head);
      for (const tool of tools) {
        const row = createElement('tr');
        row.append(
          createElement('td', '', tool.name),
          createElement('td', '', tool.httpMethod),
          createElement('td', '', tool.urlTemplate),
          createElement('td', '', tool.enabled ? '是' : '否')
        );
        const opCell = createElement('td');
        opCell.append(
          actions([
            ['编辑', () => fillToolForm(tool), 'btn-default'],
            [
              '删除',
              async () => {
                await api('/api/admin/custom-tools/' + encodeURIComponent(tool.name), { method: 'DELETE' });
                toast('已删除自定义工具：' + tool.name);
                renderSection();
              },
              'btn-danger',
            ],
          ])
        );
        row.append(opCell);
        table.append(row);
      }
      box.append(table);
    }

    const form = createElement('div', 'form-grid');
    const nameInput = input('text', '', '小写字母开头，可含数字/下划线');
    const descInput = input('text', '', '给模型看的用途说明');
    const methodSelect = createElement('select');
    for (const method of ['GET', 'POST', 'PUT', 'PATCH', 'DELETE']) {
      const option = createElement('option', '', method);
      option.value = method;
      methodSelect.append(option);
    }
    const urlInput = input('text', '', 'https://api.example.com/users/{userId}');
    const headersInput = textarea('');
    headersInput.placeholder = '{"Authorization": "Bearer xxx"}';
    const schemaInput = textarea(
      '{\n  "type": "object",\n  "properties": {\n    "userId": { "type": "string", "description": "用户 ID" }\n  },\n  "required": ["userId"]\n}'
    );
    const timeoutInput = input('number', 10000);
    const enabledInput = createElement('input');
    enabledInput.type = 'checkbox';
    enabledInput.checked = true;
    const enabledWrap = createElement('label', 'checkbox');
    enabledWrap.append(enabledInput, document.createTextNode('挂载该工具'));
    form.append(
      field('名称', nameInput, '不得与内置工具重名'),
      field('描述', descInput),
      field('请求方法', methodSelect),
      field('URL 模板', urlInput, '支持 {参数名} 占位符'),
      field('超时（毫秒）', timeoutInput, '1000 ~ 60000'),
      field('启用', enabledWrap),
      field('请求头 JSON', headersInput, '可留空；值支持静态文本'),
      field('入参 JSON Schema', schemaInput, 'type 必须为 object')
    );
    box.append(form);
    box.append(
      actions([
        [
          '新增',
          async () => {
            await api('/api/admin/custom-tools', {
              method: 'POST',
              body: collectToolForm({
                nameInput,
                descInput,
                methodSelect,
                urlInput,
                headersInput,
                schemaInput,
                timeoutInput,
                enabledInput,
              }),
            });
            toast('已新增自定义工具');
            renderSection();
          },
          'btn-primary',
        ],
        [
          '更新',
          async () => {
            const payload = collectToolForm({
              nameInput,
              descInput,
              methodSelect,
              urlInput,
              headersInput,
              schemaInput,
              timeoutInput,
              enabledInput,
            });
            await api('/api/admin/custom-tools/' + encodeURIComponent(payload.name), {
              method: 'PUT',
              body: payload,
            });
            toast('已更新自定义工具：' + payload.name);
            renderSection();
          },
        ],
      ])
    );
    return box;

    /** 把工具数据填入表单（编辑）。 */
    function fillToolForm(tool) {
      nameInput.value = tool.name;
      descInput.value = tool.description || '';
      methodSelect.value = tool.httpMethod || 'GET';
      urlInput.value = tool.urlTemplate || '';
      headersInput.value = tool.headers && Object.keys(tool.headers).length
        ? JSON.stringify(tool.headers, null, 2)
        : '';
      schemaInput.value = JSON.stringify(tool.parameters || { type: 'object', properties: {} }, null, 2);
      timeoutInput.value = tool.timeoutMs || 10000;
      enabledInput.checked = !!tool.enabled;
      toast('已载入表单，修改后点「更新」');
    }
  }

  /** 收集自定义工具表单并做前端 JSON 校验。 */
  function collectToolForm(refs) {
    const name = refs.nameInput.value.trim();
    if (!name) throw new Error('工具名称不能为空');
    return {
      name,
      description: refs.descInput.value.trim(),
      httpMethod: refs.methodSelect.value,
      urlTemplate: refs.urlInput.value.trim(),
      headers: parseJson(refs.headersInput.value, '请求头 JSON', {}),
      parameters: parseJson(refs.schemaInput.value, '入参 JSON Schema', { type: 'object', properties: {} }),
      timeoutMs: Number(refs.timeoutInput.value || 10000),
      enabled: refs.enabledInput.checked,
    };
  }

  /** 渲染「自定义技能」卡片：列表 + 新增/编辑表单。 */
  async function renderCustomSkills() {
    const skills = (await api('/api/admin/custom-skills')) || [];
    const box = card(
      '自定义技能（数据库）',
      '保存后下一次 run 生效。与内置技能同名时，运行期以数据库版本覆盖内置版本。'
    );

    if (!skills.length) {
      box.append(createElement('p', 'empty', '暂无自定义技能'));
    } else {
      const table = createElement('table', 'table');
      const head = createElement('tr');
      for (const title of ['名称', '描述', '启用', '操作']) {
        head.append(createElement('th', '', title));
      }
      table.append(head);
      for (const skill of skills) {
        const row = createElement('tr');
        row.append(
          createElement('td', '', skill.name),
          createElement('td', '', skill.description || ''),
          createElement('td', '', skill.enabled ? '是' : '否')
        );
        const opCell = createElement('td');
        opCell.append(
          actions([
            ['编辑', () => fillSkillForm(skill), 'btn-default'],
            [
              '删除',
              async () => {
                await api('/api/admin/custom-skills/' + encodeURIComponent(skill.name), { method: 'DELETE' });
                toast('已删除自定义技能：' + skill.name);
                renderSection();
              },
              'btn-danger',
            ],
          ])
        );
        row.append(opCell);
        table.append(row);
      }
      box.append(table);
    }

    const form = createElement('div', 'form-grid');
    const nameInput = input('text', '', '小写字母开头，可含数字/下划线/连字符');
    const descInput = input('text', '', '决定模型何时加载该技能');
    const contentInput = textarea('');
    contentInput.style.minHeight = '220px';
    contentInput.placeholder = '# 技能名称\n\n当用户……时，按以下步骤执行：\n1. ……';
    const enabledInput = createElement('input');
    enabledInput.type = 'checkbox';
    enabledInput.checked = true;
    const enabledWrap = createElement('label', 'checkbox');
    enabledWrap.append(enabledInput, document.createTextNode('挂载该技能'));
    form.append(
      field('名称', nameInput),
      field('描述', descInput),
      field('启用', enabledWrap),
      field('技能正文（Markdown）', contentInput)
    );
    box.append(form);
    box.append(
      actions([
        [
          '新增',
          async () => {
            await api('/api/admin/custom-skills', {
              method: 'POST',
              body: collectSkillForm({ nameInput, descInput, contentInput, enabledInput }),
            });
            toast('已新增自定义技能');
            renderSection();
          },
          'btn-primary',
        ],
        [
          '更新',
          async () => {
            const payload = collectSkillForm({ nameInput, descInput, contentInput, enabledInput });
            await api('/api/admin/custom-skills/' + encodeURIComponent(payload.name), {
              method: 'PUT',
              body: payload,
            });
            toast('已更新自定义技能：' + payload.name);
            renderSection();
          },
        ],
      ])
    );
    return box;

    /** 把技能数据填入表单（编辑）。 */
    function fillSkillForm(skill) {
      nameInput.value = skill.name;
      descInput.value = skill.description || '';
      contentInput.value = skill.content || '';
      enabledInput.checked = !!skill.enabled;
      toast('已载入表单，修改后点「更新」');
    }
  }

  /** 收集自定义技能表单。 */
  function collectSkillForm(refs) {
    const name = refs.nameInput.value.trim();
    if (!name) throw new Error('技能名称不能为空');
    return {
      name,
      description: refs.descInput.value.trim(),
      content: refs.contentInput.value,
      enabled: refs.enabledInput.checked,
    };
  }

  /** 渲染「技能 / 工具」勾选列表。 */
  async function renderToggleList(body, title, desc, kind) {
    const config = await ensureAgentConfig();
    const items = config[kind] || [];
    body.textContent = '';
    const box = card(title, desc);
    if (!items.length) {
      box.append(createElement('p', 'empty', '暂无可用项'));
      body.append(box);
      return;
    }
    const list = createElement('div', 'check-list');
    const boxes = [];
    for (const item of items) {
      const row = createElement('label', 'check-item');
      const checkbox = createElement('input');
      checkbox.type = 'checkbox';
      checkbox.checked = !!item.enabled;
      checkbox.dataset.name = item.name;
      boxes.push(checkbox);
      const text = createElement('div');
      text.append(createElement('div', 'name', item.name));
      if (item.description) text.append(createElement('div', 'desc', item.description));
      row.append(checkbox, text);
      list.append(row);
    }
    box.append(list);
    box.append(
      actions([
        [
          '保存',
          async () => {
            const disabled = boxes.filter((box) => !box.checked).map((box) => box.dataset.name);
            await saveAgentConfig(
              kind === 'tools' ? { disabledTools: disabled } : { disabledSkills: disabled }
            );
            toast('已保存' + title);
          },
          'btn-primary',
        ],
      ])
    );
    body.append(box);
  }

  // ========== 启动 ==========

  el.loginForm.addEventListener('submit', login);
  el.logout.addEventListener('click', logout);
  el.refresh.addEventListener('click', () => {
    state.agentConfig = null;
    renderSection();
  });
  window.addEventListener(
    'scroll',
    () => {
      document.body.classList.toggle('is-scrolled', window.scrollY > 4);
    },
    { passive: true }
  );

  (async function initialize() {
    try {
      const session = await fetch('/api/admin/session', {
        headers: { Accept: 'application/json', 'X-Admin-Token': state.token },
      }).then((response) => response.json());
      if (!session.configured) {
        showLogin('管理后台未配置密码（demo.admin.password），后台不可用');
        return;
      }
      if (session.authenticated) {
        showAdmin();
        return;
      }
      showLogin('');
    } catch (error) {
      showLogin('无法连接服务端：' + (error.message || error));
    }
  })();
})();
