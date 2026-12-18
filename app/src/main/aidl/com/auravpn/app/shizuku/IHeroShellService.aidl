package com.auravpn.app.shizuku;

// خدمة تعمل داخل عملية Shizuku (صلاحية shell) عبر UserService الرسمي.
// الأوامر التي تصلها تُبنى في ShizukuManager من قيم ثابتة/متحقق منها فقط.
interface IHeroShellService {
    // تنفيذ أمر shell وإرجاع مخرجاته (stdout+stderr) مع سطر أخير بصيغة __EXIT__=<code>
    String exec(String command) = 1;

    // إيقاف الخدمة (رقم المعاملة المتعارف عليه في Shizuku)
    void destroy() = 16777114;
}
