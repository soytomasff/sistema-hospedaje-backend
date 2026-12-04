package com.amauta.amauta_backend;

import com.amauta.amauta_backend.service.InventarioUbicacionService;
import com.amauta.amauta_backend.service.InventarioUbicacionService.Articulo;
import com.amauta.amauta_backend.service.InventarioUbicacionService.Movimiento;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties="spring.datasource.url=jdbc:h2:mem:mini_inventory;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
@Sql("/mini-inventory-test.sql")
class InventarioUbicacionTest {
    @Autowired InventarioUbicacionService service;
    @Autowired JdbcTemplate db;
    @Autowired com.amauta.amauta_backend.controller.StockUbicacionController legacy;
    @LocalServerPort int port;
    String actor; long reception,a1,a2;
    @BeforeEach void prepare(){
        actor="inventory-test-"+UUID.randomUUID();
        db.update("INSERT INTO usuario(username,password,rol) VALUES (?,?,?)",actor,"isolated-test-password","ADMINISTRADOR");
        reception=area("Recepcion");a1=area("Almacen 1");a2=area("Almacen 2");
    }
    long area(String name){return db.queryForObject("SELECT id FROM ubicacion_inventario WHERE nombre=?",Long.class,name);}
    long create(String name,long area,int quantity){return ((Number)service.crear(new Articulo(name+"-"+UUID.randomUUID(),"QA aislado","unidad",area,BigDecimal.valueOf(quantity)),actor).get("id")).longValue();}
    Movimiento move(long article,String type,Long from,Long to,int q,String note){return new Movimiento(article,type,from,to,BigDecimal.valueOf(q),note,null);}
    int stock(long article,long area){return db.queryForObject("SELECT stock FROM stock_ubicacion WHERE producto_id=? AND ubicacion_id=?",Integer.class,article,area);}
    @Test void registroConsultaEdicionEntradasSalidasTrasladosAjustesEHistorial(){
        long mesa=create("Mesa",a1,4),toallas=create("Toallas",reception,10),sabanas=create("Sabanas",a2,6),adicional=create("Articulo libre",a1,1);
        assertTrue(service.existencias(a1,"").stream().allMatch(x->((Number)x.get("ubicacion_id")).longValue()==a1));
        assertTrue(service.existencias(reception,"Toallas").stream().anyMatch(x->((Number)x.get("articulo_id")).longValue()==toallas));
        assertTrue(service.existencias(reception,"Mesa").isEmpty());assertEquals(6,stock(sabanas,a2));assertEquals(1,stock(adicional,a1));
        service.mover(move(mesa,"ENTRADA",null,a1,2,"Compra QA"),actor);assertEquals(6,stock(mesa,a1));
        service.mover(move(mesa,"SALIDA",a1,null,1,"Uso QA"),actor);assertEquals(5,stock(mesa,a1));
        service.mover(move(toallas,"TRASLADO",reception,a2,3,"Traslado QA"),actor);assertEquals(7,stock(toallas,reception));assertEquals(3,stock(toallas,a2));
        service.mover(move(toallas,"AJUSTE",a2,null,1,"Conteo QA"),actor);assertEquals(1,stock(toallas,a2));
        service.editar(mesa,new Articulo("Mesa editada-"+UUID.randomUUID(),"Observacion","juego",null,null));assertEquals(5,stock(mesa,a1));
        var history=service.historial(toallas,null);assertEquals(3,history.size());
        assertEquals(-2,((Number)history.getFirst().get("cantidad")).intValue());assertEquals(actor,history.getFirst().get("usuario"));
        assertEquals("AJUSTE",history.getFirst().get("tipo"));assertNotNull(history.getFirst().get("fecha"));
    }
    @Test void rechazaStockInsuficienteNegativoTrasladosInvalidosYDuplicados(){
        long id=create("Validacion",a1,2);
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"SALIDA",a1,null,3,"Uso"),actor));
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"ENTRADA",null,a1,-1,""),actor));
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"SALIDA",a1,null,1,""),actor));
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"TRASLADO",a1,a1,1,""),actor));
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"TRASLADO",a1,999999L,1,""),actor));
        assertThrows(IllegalArgumentException.class,()->service.mover(new Movimiento(id,"ENTRADA",null,a1,new BigDecimal("1.5"),"",null),actor));
        assertThrows(IllegalArgumentException.class,()->service.editar(id,new Articulo("Cambio","","unidad",a1,BigDecimal.ONE)));
        String nombre=db.queryForObject("SELECT nombre FROM producto WHERE id=?",String.class,id);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.crear(new Articulo(nombre,"","unidad",a2,BigDecimal.ONE),actor));
        assertEquals(2,stock(id,a1));assertEquals(1,service.historial(id,null).size());
    }
    @Test void fallaDelHistorialRevierteAmbosBalancesDelTraslado(){
        long id=create("Rollback",a1,5);
        assertThrows(Exception.class,()->service.mover(move(id,"TRASLADO",a1,a2,2,""),"usuario-inexistente"));
        assertEquals(5,stock(id,a1));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM stock_ubicacion WHERE producto_id=? AND ubicacion_id=?",Integer.class,id,a2));
        assertEquals(1,service.historial(id,null).size());
    }
    @Test void dosSalidasConcurrentesNoPermitenSobreventa() throws Exception{
        long id=create("Concurrencia",a1,5);var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        Callable<Boolean> operation=()->{start.await();try{service.mover(move(id,"SALIDA",a1,null,4,"Uso QA concurrente"),actor);return true;}catch(IllegalArgumentException ex){return false;}};
        try{var first=pool.submit(operation);var second=pool.submit(operation);start.countDown();assertNotEquals(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS));}
        finally{pool.shutdownNow();}assertEquals(1,stock(id,a1));assertEquals(2,service.historial(id,null).size());
    }
    @Test void stockAnteriorNoMezclaAlmacenesNuevosNiSobrescribeRecepcion(){
        long id=create("Compatibilidad",a1,2);
        service.mover(move(id,"ENTRADA",null,reception,4,"QA"),actor);
        assertTrue(legacy.listarStockPorUbicacion().stream().noneMatch(x->((Number)x.get("producto_id")).longValue()==id));
        var rejected=assertThrows(org.springframework.web.server.ResponseStatusException.class,()->legacy.guardarStock(Map.of("productoId",id,"almacenPrincipal",0,"administracion",0,"habitaciones",0,"recepcion",99)));
        assertEquals(409,rejected.getStatusCode().value());
        assertEquals(4,stock(id,reception));assertEquals(2,stock(id,a1));assertEquals(2,service.historial(id,null).size());
    }
    @Test void restriccionesFisicasEvitanNegativosYDuplicados(){
        long id=create("Restricciones",a1,1);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update("UPDATE stock_ubicacion SET stock=-1 WHERE producto_id=?",id));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update("INSERT INTO stock_ubicacion(producto_id,ubicacion_id,stock) VALUES (?,?,?)",id,a1,4));
        assertEquals(1,stock(id,a1));
    }
    @Test void httpExigeSesionCsrfYRolVigenteParaAmbosClientes() throws Exception{
        for(String role:List.of("ADMINISTRADOR","RECEPCIONISTA")){
            db.update("UPDATE usuario SET rol=? WHERE username=?",role,actor);
            var client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
            assertEquals(401,call(client,"GET","/existencias",null,null).statusCode());
            String token=JsonMapper.builder().build().readTree(call(client,"GET","/api/usuarios/csrf",null,null).body()).get("token").asString();
            assertEquals(200,call(client,"POST","/api/usuarios/login","{\"username\":\""+actor+"\",\"password\":\"isolated-test-password\"}",token).statusCode());
            token=JsonMapper.builder().build().readTree(call(client,"GET","/api/usuarios/csrf",null,null).body()).get("token").asString();
            String body="{\"nombre\":\"HTTP-"+UUID.randomUUID()+"\",\"unidad\":\"paquete\",\"ubicacionId\":"+a1+",\"cantidad\":2}";
            assertEquals(403,call(client,"POST","/articulos",body,null).statusCode());
            var created=call(client,"POST","/articulos",body,token);assertEquals(200,created.statusCode(),created.body());
            // Separate HTTP clients (web/mobile) see the same committed record on the same H2 backend.
            var other=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
            String otherToken=JsonMapper.builder().build().readTree(call(other,"GET","/api/usuarios/csrf",null,null).body()).get("token").asString();
            assertEquals(200,call(other,"POST","/api/usuarios/login","{\"username\":\""+actor+"\",\"password\":\"isolated-test-password\"}",otherToken).statusCode());
            assertEquals(call(client,"GET","/existencias",null,null).body(),call(other,"GET","/existencias",null,null).body());
            db.update("UPDATE usuario SET rol='USUARIO' WHERE username=?",actor);
            assertEquals(403,call(client,"GET","/existencias",null,null).statusCode());
            assertEquals(403,call(client,"POST","/articulos",body,token).statusCode());
        }
    }
    @Test void conservaOchentaUnidadesAnterioresSinDuplicarTotales(){
        long id=create("Anterior",a1,7);
        db.update("INSERT INTO stock_ubicacion(producto_id,ubicacion_id,stock) VALUES (?,1,50),(?,2,8),(?,3,22)",id,id,id);
        service.mover(move(id,"TRASLADO",a1,a2,2,"QA"),actor);
        var row=legacy.listarStockPorUbicacion().stream().filter(x->((Number)x.get("producto_id")).longValue()==id).findFirst().orElseThrow();
        assertEquals(80,((Number)row.get("total")).intValue());
        assertEquals(50,stock(id,1)); assertEquals(8,stock(id,2)); assertEquals(22,stock(id,3));
        assertEquals(5,stock(id,a1)); assertEquals(2,stock(id,a2));
        assertThrows(IllegalArgumentException.class,()->service.mover(move(id,"SALIDA",1L,null,1,"QA"),actor));
        assertEquals(List.of(4L,5L,6L),service.ubicaciones().stream().map(x->((Number)x.get("id")).longValue()).toList());
    }
    @Test void catalogoAnteriorNoSeEditaNiImpideRegistroManualConMismoNombre(){
        long old=create("Foco anterior",a1,0);
        String name=db.queryForObject("SELECT nombre FROM producto WHERE id=?",String.class,old);
        db.update("INSERT INTO stock_ubicacion(producto_id,ubicacion_id,stock) VALUES (?,1,50),(?,2,8),(?,3,22)",old,old,old);
        db.update("DELETE FROM stock_ubicacion WHERE producto_id=? AND ubicacion_id IN (4,5,6)",old);
        assertTrue(service.articulos().stream().noneMatch(x->((Number)x.get("id")).longValue()==old));
        assertThrows(IllegalArgumentException.class,()->service.editar(old,new Articulo("Cambio no permitido","","unidad",null,null)));
        long fresh=((Number)service.crear(new Articulo(name,"Manual","unidad",a2,BigDecimal.ONE),actor).get("id")).longValue();
        assertNotEquals(old,fresh); assertEquals(1,stock(fresh,a2));
        assertEquals(name,db.queryForObject("SELECT nombre FROM producto WHERE id=?",String.class,old));
        assertEquals(50,stock(old,1)); assertEquals(8,stock(old,2)); assertEquals(22,stock(old,3));
    }
    HttpResponse<String> call(HttpClient c,String method,String path,String body,String token)throws Exception{
        String route=path.startsWith("/api/")?path:"/api/stock-ubicacion"+path;
        var b=HttpRequest.newBuilder(URI.create("http://localhost:"+port+route));if(token!=null)b.header("X-XSRF-TOKEN",token);
        if(body!=null)b.header("Content-Type","application/json");
        return c.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
}
