export function createPage({ React, ui }) {
  const h = React.createElement;
  return function Inventory({ api }) {
    const [settings, configure] = React.useState(null);
    const [category, choose] = React.useState('');
    const [page, setPage] = React.useState({ items: [], total: 0, page: 0 });
    const [name, setName] = React.useState('');
    const [editing, edit] = React.useState(null);
    const [busy, setBusy] = React.useState(false);
    const [detail, select] = React.useState(null);
    const [notice, show] = React.useState('');
    const alive = React.useRef(true);
    const pending = React.useRef(false);

    async function run(action, record) {
      if (pending.current) return;
      pending.current = true;
      setBusy(true);
      show('');
      select(null);
      try {
        if (action === 'detail') {
          const result = await api.call('detail', { path: { id: record.id } });
          if (alive.current) select(result);
          return;
        }
        if (action === 'list') {
          configure(null);
          choose('');
          const current = await api.call('settings');
          if (!alive.current) return;
          configure(current);
        } else if (action !== 'page') {
          const payload = action === 'create' ? { body: { name: name.trim(), category } }
            : action === 'rename' ? { path: { id: record.id }, body: { name: name.trim(), version: record.version } }
            : { path: { id: record.id }, query: { version: record.version } };
          const result = await api.call(action, payload);
          if (!alive.current) return;
          if (result.changed === false) show('记录已变更，请核对后重试。');
          else if (action !== 'remove') { setName(''); edit(null); }
        }
        const number = action === 'page' ? record - 1 : action === 'list' || action === 'create' ? 0 : page.page;
        let next = await api.call('list', { query: { page: number, size: 10 } });
        if (alive.current && !next.items.length && number > 0)
          next = await api.call('list', { query: { page: 0, size: 10 } });
        if (alive.current) setPage(next);
      } catch (error) {
        if (alive.current) {
          if (error.status === 403) { configure(null); choose(''); setPage({ items: [], total: 0, page: 0 }); }
          show(error.status === 403 ? '当前配置或操作未获授权。' : '操作未完成，请刷新后核对当前分类和名称长度。');
        }
      } finally {
        pending.current = false;
        if (alive.current) setBusy(false);
      }
    }

    React.useEffect(() => {
      alive.current = true;
      run('list');
      return () => { alive.current = false; };
    }, []);

    const action = (label, callback, extra = {}) => h(ui.Button, {
      size: 'small', htmlType: 'button', disabled: busy, onClick: callback, ...extra
    }, label);

    return h(ui.Card, { title: '插件资产台账', extra: action('刷新', () => run('list')) },
      settings && h('form', { className: 'asset-form', onSubmit(event) {
        event.preventDefault();
        if (name.trim() && (editing || category) && name.trim().length <= settings.maxLength) run(editing ? 'rename' : 'create', editing);
      } },
        !editing && h('label', { htmlFor: 'asset-category' }, '资产分类'),
        !editing && h('select', { id: 'asset-category', disabled: busy, value: category,
            onChange: event => choose(event.target.value), required: true },
          h('option', { value: '' }, '请选择分类'),
          settings.categories.map(option => h('option', { value: option.value, key: option.value }, option.label))),
        h('label', { htmlFor: 'asset-name' }, '资产名称'),
        h(ui.Input, { value: name, onChange: setName, id: 'asset-name', maxLength: settings.maxLength, disabled: busy, placeholder: '最多 ' + settings.maxLength + ' 个字符' }),
        h(ui.Button, { htmlType: 'submit', type: 'primary', disabled: busy || !name.trim() || (!editing && !category) || name.trim().length > settings.maxLength }, editing ? '保存' : '新增'),
        editing && action('取消', () => { edit(null); setName(''); })
      ),
      notice && h('p', { role: 'alert' }, notice),
      detail && h('section', { 'aria-label': '资产详情' },
        h('h3', null, '资产详情', action('关闭详情', () => select(null), { type: 'text' })),
        h('p', null, detail.name + ' · 版本 ' + detail.version),
        h('p', null, '资产 ID ' + detail.id),
        h('p', null, '负责人 ' + detail.owner_id + ' · 部门 ' + detail.department_id)),
      h(ui.Table, { data: page.items, loading: busy, rowKey: 'id', scroll: { x: 800 },
        pagination: { pageSize: 10, current: page.page + 1, total: page.total, showTotal: true,
          onChange: number => run('page', number) },
        columns: [
          { title: '资产名称', dataIndex: 'name' },
          { title: '分类', dataIndex: 'category', render: value =>
            settings?.categories.find(c => c.value === value)?.label || (value === 'unclassified' ? '待分类' : '不可用') },
          { title: '负责人', dataIndex: 'owner' },
          { title: '部门', dataIndex: 'department' },
          { title: '版本', dataIndex: 'version', width: 75 },
          { title: '操作', width: 208, render: (_, record) => h(ui.Space, null,
              action('详情', () => run('detail', record), { type: 'text' }),
              action('改名', () => { setName(record.name); edit(record); }, { type: 'text' }),
              action('删除', () => {
                if (window.confirm('确认删除“' + record.name + '”？')) run('remove', record);
              }, { type: 'text', status: 'danger' })
          ) }
        ] })
    );
  };
}
