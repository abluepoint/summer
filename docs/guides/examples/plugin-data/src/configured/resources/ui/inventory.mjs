export function createPage({ React, ui }) {
  const h = React.createElement;
  return function Inventory({ api }) {
    const [settings, configure] = React.useState(null);
    const [category, choose] = React.useState('');
    const [rows, setRows] = React.useState([]);
    const [name, setName] = React.useState('');
    const [editing, edit] = React.useState(null);
    const [busy, setBusy] = React.useState(false);
    const [notice, show] = React.useState('');
    const alive = React.useRef(true);
    const pending = React.useRef(false);

    async function run(action, record) {
      if (pending.current) return;
      pending.current = true;
      setBusy(true);
      show('');
      try {
        if (action === 'list') {
          configure(null);
          choose('');
          const current = await api.call('settings');
          if (!alive.current) return;
          configure(current);
        } else {
          const payload = action === 'create' ? { body: { name: name.trim(), category } }
            : action === 'rename' ? { path: { id: record.id }, body: { name: name.trim(), version: record.version } }
            : { path: { id: record.id }, query: { version: record.version } };
          const result = await api.call(action, payload);
          if (!alive.current) return;
          if (result.changed === false) show('记录已变更，请核对后重试。');
          else if (action !== 'remove') { setName(''); edit(null); }
        }
        const next = await api.call('list');
        if (alive.current) setRows(next);
      } catch (error) {
        if (alive.current) {
          if (error.status === 403) { configure(null); choose(''); setRows([]); }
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
      settings && !editing && h('small', null, '分类仅用于提交校验，本版台账不保存分类。'),
      notice && h('p', { role: 'alert' }, notice),
      h(ui.Table, { data: rows, loading: busy, rowKey: 'id', pagination: { pageSize: 10 },
        columns: [
          { title: '资产名称', dataIndex: 'name' },
          { title: '版本', dataIndex: 'version', width: 75 },
          { title: '操作', width: 156, render: (_, record) => h(ui.Space, null,
              action('改名', () => { setName(record.name); edit(record); }, { type: 'text' }),
              action('删除', () => {
                if (window.confirm('确认删除“' + record.name + '”？')) run('remove', record);
              }, { type: 'text', status: 'danger' })
          ) }
        ] })
    );
  };
}
