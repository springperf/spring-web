<#ftl output_format="HTML">
Hello, ${name!"anon"}!
Missing=${missing!"fallback"}
Size=${.data_model?size}
Items=<#list items![] as item>${item},</#list>
