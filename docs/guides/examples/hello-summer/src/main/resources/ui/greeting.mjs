export function createPage({ React, ui }) {
  const h = React.createElement;

  return function GreetingPage({ api }) {
    const [name, setName] = React.useState('Summer');
    const [message, setMessage] = React.useState('');
    const [busy, setBusy] = React.useState(false);
    const current = React.useRef(true);
    React.useEffect(() => {
      current.current = true;
      return () => { current.current = false; };
    }, []);

    async function greet(event) {
      event.preventDefault();
      if (busy || !name.trim()) return;
      setBusy(true);
      setMessage('');
      try {
        const result = await api.call('greet', { query: { name: name.trim() } });
        if (current.current) setMessage(result.message);
      } catch (error) {
        if (current.current) {
          setMessage(error.status === 403 ? '当前账号没有调用权限。' : '未能获取问候语，请稍后重试。');
        }
      } finally {
        if (current.current) setBusy(false);
      }
    }

    return h(ui.Card, { title: '插件问候' },
      h('form', { className: 'greeting', onSubmit: greet },
        h('label', { htmlFor: 'hello-summer-name' }, '称呼'),
        h(ui.Input, {
          id: 'hello-summer-name', value: name, onChange: setName,
          disabled: busy, required: true, maxLength: 120
        }),
        h(ui.Button, {
          htmlType: 'submit', type: 'primary', loading: busy, disabled: busy || !name.trim()
        }, '获取问候'),
        h('output', { htmlFor: 'hello-summer-name', role: 'status' }, message)
      )
    );
  };
}
