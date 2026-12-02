import {resolve} from 'node:path';

// Real rendered controls and real responses only. Passwords stay in process memory.
export async function runFlows(page,{base,out,check,setStage,setSafeScreenshot}) {
 const user='ui-'+process.env.SUMMER_E2E_RUN;
 const password=process.env.SUMMER_E2E_NEW_PASSWORD;
 const orgName='Live UI '+process.env.SUMMER_E2E_RUN;
 const drawer=page.locator('.arco-drawer');
 const response=(path,method)=>{const pending=page.waitForResponse(r=>new URL(r.url()).pathname===path&&r.request().method()===method);pending.catch(()=>{});return pending;};
 const body=async r=>{const value=await r.json();return value.data??value;};
 const btn=name=>page.getByRole('button',{name,exact:true});
 const goUsers=async()=>{const ready=response('/api/users','GET');await page.goto(base+'/auth-users');await (await ready).finished();await page.getByRole('cell',{name:process.env.SUMMER_E2E_USERNAME,exact:true}).waitFor();};
 const orgBase='/api/v1/enterprises/ent-acme';
 const modal=page.getByRole('dialog');
 const goOrg=async()=>{const ready=response(orgBase+'/departments','GET');await page.goto(base+'/organization');await (await ready).finished();await page.getByRole('tree',{name:'企业部门'}).waitFor();};
 setStage('ui_user_create');await goUsers();await btn('新建用户').click();
 await drawer.getByRole('button',{name:'创建',exact:true}).click();
 await drawer.getByText('请输入不超过 128 个字符的用户名',{exact:true}).waitFor();check('ui_user_invalid_input_visible',true);
 await page.getByLabel('用户名',{exact:true}).fill(user);setSafeScreenshot(false);
 await page.getByLabel('初始密码',{exact:true}).fill(password);
 let pending=response('/api/users','POST');await drawer.getByRole('button',{name:'创建',exact:true}).click();let r=await pending;
 check('ui_user_created_real_http',r.status()===200,{status:r.status()});await drawer.waitFor({state:'hidden'});setSafeScreenshot(true);
 const row=page.getByRole('row').filter({hasText:user});await row.getByRole('button',{name:'停用',exact:true}).waitFor();
 setStage('ui_user_duplicate');await btn('新建用户').click();await page.getByLabel('用户名',{exact:true}).fill(user);setSafeScreenshot(false);await page.getByLabel('初始密码',{exact:true}).fill(password);
 pending=response('/api/users','POST');await drawer.getByRole('button',{name:'创建',exact:true}).click();r=await pending;
 check('ui_duplicate_user_controlled_conflict',r.status()===409,{status:r.status()});await drawer.getByText(/用户已存在或数据发生冲突/).waitFor();
 check('ui_duplicate_preserves_username',await page.getByLabel('用户名',{exact:true}).inputValue()===user);
 await page.getByLabel('初始密码',{exact:true}).fill('');setSafeScreenshot(true);
 await page.screenshot({path:resolve(out,'user-conflict-safe.png'),fullPage:true});
 await drawer.getByRole('button',{name:'取消',exact:true}).click();await btn('放弃修改').click();await drawer.waitFor({state:'hidden'});
 setStage('ui_user_disable_restore');
 pending=response('/api/users/'+user,'PATCH');await row.getByRole('button',{name:'停用',exact:true}).click();r=await pending;
 await row.getByRole('button',{name:'恢复',exact:true}).waitFor();check('ui_user_disabled_real_http',r.status()===200,{status:r.status()});
 pending=response('/api/users/'+user,'PATCH');await row.getByRole('button',{name:'恢复',exact:true}).click();r=await pending;
 await row.getByRole('button',{name:'停用',exact:true}).waitFor();check('ui_user_restored_real_http',r.status()===200,{status:r.status()});
 await page.screenshot({path:resolve(out,'users-crud.png'),fullPage:true});

 setStage('ui_organization_create');await goOrg();await btn('新建下级部门').click();
 await modal.getByLabel('部门名称',{exact:true}).fill(orgName);
 pending=response(orgBase+'/departments','POST');await modal.locator('.arco-btn-primary').click();r=await pending;
 check('ui_organization_created_real_http',r.status()===200,{status:r.status()});await modal.waitFor({state:'hidden'});
 const tree=page.getByRole('tree',{name:'企业部门'});await tree.getByText(orgName,{exact:true}).click();
 setStage('ui_organization_edit');await btn('编辑部门').click();
 const updatedName=orgName+' Edited';await modal.getByLabel('部门名称',{exact:true}).fill(updatedName);
 pending=page.waitForResponse(r=>r.url().includes(orgBase+'/departments/')&&r.request().method()==='PUT');
 await modal.locator('.arco-btn-primary').click();r=await pending;
 check('ui_organization_edited_real_http',r.status()===200,{status:r.status()});await modal.waitFor({state:'hidden'});

 setStage('ui_organization_assignments');
 await btn('添加成员').click();
 const username=process.env.SUMMER_E2E_USERNAME;
 const picker=modal.getByRole('combobox',{name:'搜索人员'});await picker.click();await picker.locator('input').fill(username);
 await page.getByRole('option').filter({hasText:username}).first().click();
 const staff=()=>page.waitForResponse(r=>r.url().includes(orgBase+'/departments/') && r.url().includes('/members/') && r.request().method()==='PUT');
 pending=staff();await modal.locator('.arco-btn-primary').click();r=await pending;await modal.waitFor({state:'hidden'});
 check('ui_department_member_joined',r.status()===200,{status:r.status()});
 const staffRow=page.getByRole('row').filter({has:page.getByRole('cell',{name:username,exact:true})});
 await staffRow.getByRole('button',{name:'指定负责人'}).click();pending=staff();await modal.locator('.arco-btn-primary').click();r=await pending;await modal.waitFor({state:'hidden'});
 check('ui_department_leader_assigned',r.status()===200,{status:r.status()});
 await goOrg();await tree.getByText(updatedName,{exact:true}).click();
 await staffRow.getByRole('button',{name:'解除负责人'}).waitFor();
 await page.screenshot({path:resolve(out,'organization-management.png'),fullPage:true});

 setStage('ui_member_status');await page.goto(base+'/enterprise/users');const memberRow=page.getByRole('row').filter({has:page.getByRole('cell',{name:'alice',exact:true})});
 for(const [action,label,next] of [['disable','停用','启用'],['enable','启用','停用']]){
   await memberRow.getByRole('button',{name:label,exact:true}).click();pending=response(orgBase+'/members/member-alice:'+action,'POST');
   await modal.getByRole('button',{name:'确认'+label,exact:true}).click();r=await pending;await memberRow.getByRole('button',{name:next,exact:true}).waitFor();
   check('ui_member_'+action+'_real_http',r.status()===200,{status:r.status()});
 }
 setStage('ui_ungranted_identity');
 const restrictedContext=await page.context().browser().newContext({viewport:{width:1440,height:1000}});
 const restricted=await restrictedContext.newPage();restricted.setDefaultTimeout(20000);let errors=0;restricted.on('pageerror',()=>errors++);
 try {
  await restricted.goto(base+'/auth-users');await restricted.locator('input[autocomplete="username"]').fill(user);
  setSafeScreenshot(false);await restricted.locator('input[autocomplete="current-password"]').fill(password);
  await restricted.getByRole('button',{name:'登录',exact:true}).click();await restricted.waitForURL(base+'/auth-users');setSafeScreenshot(true);
  await restricted.getByText('对不起，您没有访问该资源的权限',{exact:true}).waitFor();
  check('ui_ungranted_user_management_denied',await restricted.getByRole('button',{name:'新建用户',exact:true}).count()===0);
  await restricted.goto(base+'/organization');await restricted.getByText('对不起，您没有访问该资源的权限',{exact:true}).waitFor();
  check('ui_ungranted_organization_management_denied',await restricted.getByRole('button',{name:'新建下级部门',exact:true}).count()===0);
  check('ui_ungranted_page_has_no_javascript_errors',errors===0);
  await restricted.screenshot({path:resolve(out,'ungranted-access.png'),fullPage:true});
 } finally { await restrictedContext.close();setSafeScreenshot(true); }
}
