import defaultSettings from '../settings.json';
import { readMenuWidth } from './menuWidthPreference';
export interface GlobalState {
  settings?: typeof defaultSettings;
  userInfo?: {
    subject?: string;
    name?: string;
    avatar?: string;
    job?: string;
    organization?: string;
    location?: string;
    email?: string;
    permissions: Record<string, string[]>;
  };
  userLoading?: boolean;
  avatarRevision?: number;
}

const initialState: GlobalState = {
  settings: { ...defaultSettings, menuWidth: readMenuWidth() },
  userInfo: {
    permissions: {},
  },
};

export default function store(state = initialState, action) {
  switch (action.type) {
    case 'update-settings': {
      const { settings } = action.payload;
      return {
        ...state,
        settings,
      };
    }
    case 'update-userInfo': {
      const { userInfo = initialState.userInfo, userLoading } = action.payload;
      return {
        ...state,
        userLoading,
        userInfo,
      };
    }
    case 'refresh-avatar':
      return { ...state, avatarRevision: (state.avatarRevision || 0) + 1 };
    case 'update-avatar':
      if (state.userInfo?.subject !== action.payload.subject) return state;
      return {
        ...state,
        userInfo: { ...state.userInfo, avatar: action.payload.avatar },
      };
    default:
      return state;
  }
}
