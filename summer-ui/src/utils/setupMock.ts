export const exampleMocksEnabled =
  process.env.NODE_ENV === 'development' &&
  import.meta.env.VITE_ENABLE_MOCK !== 'false';

export default (config: { mock?: boolean; setup: () => void }) => {
  const { mock = exampleMocksEnabled, setup } = config;
  if (mock === false) return;
  setup();
};
