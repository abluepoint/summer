export type SendReason = 'INVALID_ADDRESS' | 'PASSWORD_REQUIRED' | 'CREDENTIAL_UNAVAILABLE' | 'AUTHENTICATION' | 'TLS' | 'TIMEOUT'
  | 'CONNECTION' | 'SENDER_REJECTED' | 'RECIPIENT_REJECTED' | 'MESSAGE_REJECTED';

export function smtpFailure(reason: SendReason | null, code: number | null,
  tr: (zh: string, en: string) => string) {
  const messages: Record<SendReason, string> = {
    INVALID_ADDRESS: tr('发件邮箱或收件邮箱格式无效。', 'The sender or recipient address is invalid.'),
    PASSWORD_REQUIRED: tr('请先在该账号的「设置密码」中保存 SMTP 密码或授权码。',
      'Set the SMTP password or app password for this account first.'),
    CREDENTIAL_UNAVAILABLE: tr('无法读取已保存的密码，请重新保存密码并检查服务的主密钥。', 'The saved password could not be read. Save it again and check the service master key.'),
    AUTHENTICATION: tr('SMTP 认证失败，请检查用户名、密码或授权码。', 'SMTP authentication failed. Check the username, password or app password.'),
    TLS: tr('无法建立加密连接，请检查 SMTP 服务器、端口、SSL、STARTTLS 和证书。', 'The encrypted connection failed. Check the SMTP host, port, SSL, STARTTLS and certificate.'),
    TIMEOUT: tr('与 SMTP 服务器通信超时，无法确认邮件是否已被接受。', 'The SMTP connection timed out. Acceptance could not be confirmed.'),
    CONNECTION: tr('无法连接 SMTP 服务器，请检查服务器域名、端口和网络。', 'Could not connect to the SMTP server. Check the host, port and network.'),
    SENDER_REJECTED: tr('SMTP 服务器拒绝了发件邮箱，请检查账号的发件权限。', 'The SMTP server rejected the sender. Check its sending permissions.'),
    RECIPIENT_REJECTED: tr('SMTP 服务器拒绝了收件邮箱，请核对收件地址和服务器投递规则。', 'The SMTP server rejected the recipient. Check the address and server delivery rules.'),
    MESSAGE_REJECTED: tr('SMTP 服务器未接受这封邮件，请检查服务器的发送限制。', 'The SMTP server did not accept the message. Check its sending limits.'),
  };
  const message = (reason && messages[reason]) || tr('发送失败，请重试。', 'Sending failed. Try again.');
  return code ? `${message} (SMTP ${code})` : message;
}
