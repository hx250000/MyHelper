export function getRegistrationError(username, password, confirmation) {
  const name = username.trim()
  if (!name) return '用户名不能为空'
  if (name.length > 64) return '用户名不能超过 64 个字符'
  if (!password.trim()) return '密码不能为空'
  if ([...password].length < 8) return '密码至少需要 8 个字符'
  if (new TextEncoder().encode(password).length > 72) return '密码不能超过 72 个 UTF-8 字节'
  if (password !== confirmation) return '两次输入的密码不一致'
  return ''
}
