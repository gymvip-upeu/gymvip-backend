"""One-shot, deterministic V4 package migration; run --inventory before --apply.

Does not read environment files or generated/graph files. The CSV is also the
recoverable map of original fully qualified class names for reviewers.
"""
from pathlib import Path
import argparse
import collections
import csv
import re

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/main/java'
MATRIX = ROOT.parent / 'documentos/GYM-VIP-V4/04-MATRIZ-MIGRACION-PAQUETES.csv'
SPECIAL = {
    'SaasExceptionAdvice': 'exception', 'SaasCalculations': 'model',
    'CatalogImageValidator': 'validator', 'MemberSupplementStock': 'repository',
    'AccountPasswordPolicy': 'security', 'CredentialDelegationPolicy': 'security',
    'PlanOwnershipPolicy': 'security', 'OrderScopeGuard': 'security',
    'CommercialMediaPolicy': 'validator', 'ImageUploadPolicy': 'validator',
    'DataImportRowValidation': 'validator', 'DataImportPolicy': 'model',
    'PrivacyRequestPolicy': 'model', 'SupportTicketPolicy': 'model',
    'DeploymentRevision': 'util', 'ReminderSchedule': 'scheduler',
    'PushOutboxWorker': 'scheduler', 'RateLimitSchedulingConfiguration': 'config',
    'CommsServiceClient': 'integration', 'ApiPeruDevRucClient': 'integration',
    'ApiPeruDevIdentityProvider': 'integration', 'IdentityLookupProvider': 'integration',
    'CulqiClient': 'integration', 'HttpCulqiClient': 'integration',
    'PaymentGatewayProvider': 'integration', 'ManualVerificationGatewayProvider': 'integration',
}

def destination(path, package):
    name = path.stem
    if name == 'GymVipApplication':
        return package
    if name in SPECIAL:
        return 'com.gymvip.' + SPECIAL[name]
    if name.endswith('Controller'):
        return 'com.gymvip.controller'
    if name.endswith('Repository'):
        return 'com.gymvip.repository'
    if name.endswith('Entity'):
        return 'com.gymvip.entity'
    if '.dto' in package or name.endswith('Dtos'):
        return 'com.gymvip.dto'
    if '.mapper' in package:
        return 'com.gymvip.mapper'
    if '.application' in package or package in ('com.gymvip.training', 'com.gymvip.catalog', 'com.gymvip.saas.service'):
        return 'com.gymvip.service'
    return package

def inventory():
    entries = []
    for path in sorted(SOURCE.rglob('*.java')):
        code = path.read_text(encoding='utf-8-sig')
        package = re.search(r'^package ([^;]+);', code, re.M).group(1)
        target = destination(path, package)
        entries.append(dict(path=path, package=package, target=target, name=path.stem, code=code))
    return entries

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--apply', action='store_true')
    args = parser.parse_args()
    entries = inventory()
    if not any(e['package'].startswith('com.gymvip.features.') for e in entries):
        raise SystemExit('Migration already applied: preserve the original inventory CSV.')
    targets = collections.Counter(e['target'] + '.' + e['name'] for e in entries)
    collisions = [name for name, count in targets.items() if count > 1]
    if collisions:
        raise SystemExit('Class collisions: ' + ', '.join(collisions))
    groups = collections.defaultdict(list)
    for entry in entries:
        groups[entry['package']].append(entry)
    references = {e['package']+'.'+e['name']: e['target']+'.'+e['name'] for e in entries if e['package'] != e['target']}
    tests = [(p, p.read_text(encoding='utf-8-sig')) for p in (ROOT/'src/test').rglob('*.java')]
    MATRIX.parent.mkdir(parents=True, exist_ok=True)
    with MATRIX.open('w', encoding='utf-8', newline='') as stream:
        writer = csv.writer(stream)
        writer.writerow(['Archivo original','Paquete original','Clase','Responsabilidad actual','Paquete destino','Dependencias','Posibles colisiones','Pruebas afectadas','Riesgo','Estado'])
        for entry in entries:
            related = [str(p.relative_to(ROOT)).replace('\\','/') for p,c in tests if re.search(r'\b'+entry['name']+r'\b',c)]
            deps = re.findall(r'^import (com\.gymvip\.[^;]+);',entry['code'],re.M)
            risk = 'ALTO: JDBC y negocio heredados' if 'JdbcTemplate' in entry['code'] and entry['name'].endswith('Controller') else 'MEDIO' if entry['package'] != entry['target'] else 'BAJO'
            writer.writerow([str(entry['path'].relative_to(ROOT)).replace('\\','/'),entry['package'],entry['name'],entry['target'].split('.')[-1],entry['target'],'; '.join(deps),'NINGUNA','; '.join(related),risk,'MOVIDO' if args.apply and entry['package'] != entry['target'] else 'SIN MOVIMIENTO' if entry['package'] == entry['target'] else 'PLANIFICADO'])
    print(f'Inventory: {len(entries)} classes; {len(references)} moves; no collisions')
    if not args.apply:
        return
    # Snapshot all tracked textual files before any move. Expand old package-star
    # imports and restore imports formerly supplied by package visibility.
    paths = [p for directory in ('src','scripts','docs','.github') for p in (ROOT/directory).rglob('*') if p.is_file() and p.suffix in ('.java','.xml','.yml','.yaml','.properties','.md','.ps1','.json')]
    paths += [ROOT/'README.md']
    class_by_path = {e['path']:e for e in entries}
    for path in paths:
        code = path.read_text(encoding='utf-8-sig')
        old = code
        if path.suffix == '.java':
            match = re.search(r'^package ([^;]+);',code,re.M)
            old_package = match.group(1) if match else None
            new_package = class_by_path[path]['target'] if path in class_by_path else old_package
            extra = []
            for package, peers in groups.items():
                wildcard = 'import '+package+'.*;'
                if wildcard in code:
                    code = code.replace(wildcard,'\n'.join('import '+p['target']+'.'+p['name']+';' for p in peers))
                if package == old_package:
                    for peer in peers:
                        if peer['path'] != path and peer['target'] != new_package and re.search(r'\b'+peer['name']+r'\b',code):
                            extra.append('import '+peer['target']+'.'+peer['name']+';')
            for original, target in sorted(references.items(),key=lambda pair:len(pair[0]),reverse=True):
                code = re.sub(re.escape(original)+r'(?=[^\w$]|$)',lambda _:target,code)
            if path in class_by_path:
                code = re.sub(r'^package [^;]+;', 'package '+new_package+';', code,count=1,flags=re.M)
            if extra:
                extra = [i for i in sorted(set(extra)) if i not in code]
                code = re.sub(r'(^package [^;]+;)',lambda m:m.group(1)+'\n\n'+'\n'.join(extra),code,count=1,flags=re.M)
        else:
            for original,target in sorted(references.items(),key=lambda pair:len(pair[0]),reverse=True):
                code = code.replace(original,target)
        if path.name == 'SaasExceptionAdvice.java':
            # The old advice matched exactly the four SaaS controllers. Keeping
            # basePackages after centralization would broaden its HTTP behavior.
            code = code.replace('@RestControllerAdvice(basePackages = "com.gymvip.saas.controller")', '@RestControllerAdvice(assignableTypes = {com.gymvip.controller.CommercialAndGroupController.class,\n        com.gymvip.controller.MemberWellnessAndConsentController.class, com.gymvip.controller.PublicSaasController.class,\n        com.gymvip.controller.SaasPlatformController.class})')
        if path.name == 'OrderScopeGuard.java':
            code = code.replace('    static final String SCOPED_FROM', '    public static final String SCOPED_FROM')
        if path.name in ('SaasPlatformRepository.java','B2CExperienceRepository.java'):
            code = code.replace('import org.springframework.stereotype.Service;','import org.springframework.stereotype.Repository;').replace('@Service','@Repository')
        entry = class_by_path.get(path)
        target_path = SOURCE / Path(*entry['target'].split('.')) / path.name if entry else path
        if target_path != path:
            target_path.parent.mkdir(parents=True,exist_ok=True)
            target_path.write_text(code,encoding='utf-8',newline='')
            path.unlink()
        elif code != old:
            path.write_text(code,encoding='utf-8',newline='')
    # Preserve package-private provider test constructors without widening production APIs.
    old_test = ROOT / 'src/test/java/com/gymvip/features/organization/application/ApiPeruDevRucClientTest.java'
    if old_test.exists():
        new_test = ROOT / 'src/test/java/com/gymvip/integration/ApiPeruDevRucClientTest.java'
        new_test.parent.mkdir(parents=True, exist_ok=True)
        new_test.write_text(old_test.read_text(encoding='utf-8').replace('package com.gymvip.features.organization.application;', 'package com.gymvip.integration;'), encoding='utf-8')
        old_test.unlink()
    # Only prune verified empty source directories; never delete user files.
    for directory in sorted(SOURCE.rglob('*'),key=lambda p:len(p.parts),reverse=True):
        if directory.is_dir() and not any(directory.iterdir()):
            directory.rmdir()
    print('Applied package declarations, explicit and implicit imports, FQCNs, advice scope and stereotypes.')

if __name__ == '__main__':
    main()
