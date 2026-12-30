export function createPage({ React, ui }) {
  const h = React.createElement;
  return function Greeting({ api }) {
    const [name, setName] = React.useState('Summer');
    const [message, setMessage] = React.useState('');
    const [busy, setBusy] = React.useState(false);
    const mounted = React.useRef(true);
    React.useEffect(() => () => { mounted.current = false; }, []);

    async function send(english) {
      if (!name.trim() || busy) return;
      setBusy(true);
      try {
        const reply = english
          ? await api.call('translate', { path: { language: 'en' }, body: { name } })
          : await api.call('greet', { query: { name } });
        if (mounted.current) setMessage(reply.message);
      } catch (error) {
        if (mounted.current) setMessage(error.status === 403 ? '当前账号没有调用权限。' : '请求失败，请重试。');
      } finally {
        if (mounted.current) setBusy(false);
      }
    }

    return h(ui.Card, { title: 'Spring 问候' },
      h('form', { className: 'greeting', onSubmit: e => { e.preventDefault(); send(false); } },
        h('label', { htmlFor: 'hello-spring-name' }, '称呼'),
        h(ui.Input, { id: 'hello-spring-name', value: name, onChange: setName, maxLength: 120, disabled: busy }),
        h(ui.Space, null,
          h(ui.Button, { htmlType: 'submit', type: 'primary', disabled: busy || !name.trim() }, '中文问候'),
          h(ui.Button, { htmlType: 'button', onClick: () => send(true), disabled: busy || !name.trim() }, '英文问候')
        ),
        h('output', { role: 'status', htmlFor: 'hello-spring-name' }, message)
      )
    );
  };
}
