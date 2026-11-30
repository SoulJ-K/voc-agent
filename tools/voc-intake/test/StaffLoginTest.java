import java.util.Map;
public final class StaffLoginTest {
    public static void main(String[] args) throws Exception {
        String credential=java.util.UUID.randomUUID().toString();
        var accounts=new StaffLogin.Credentials(Map.of("order",credential));
        if(!accounts.matches("order",credential) || accounts.matches("shipping",credential)
                || accounts.matches("order","") || accounts.matches("order","wrong")) throw new AssertionError();
        System.out.println("PASS 가상 직원 계정 인증");
    }
}
