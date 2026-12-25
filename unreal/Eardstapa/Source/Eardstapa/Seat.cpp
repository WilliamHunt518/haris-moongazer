#include "Seat.h"

#include "CollisionQueryParams.h"
#include "Engine/World.h"
#include "Place.h"
#include "Vehicle.h"

EView FSeat::Named(const FString& Name)
{
	return Name == TEXT("chase") ? EView::Chase : Name == TEXT("cockpit") ? EView::Cockpit : Name == TEXT("down") ? EView::Down : EView::Nose;
}

void FSeat::Sit(EView View, double Tilt, const AVehicle& Vehicle, const APlace* Place, double Seconds)
{
	const FVector At = Vehicle.GetActorLocation();
	const double Points = Vehicle.GetActorRotation().Yaw;
	const bool bAir = Vehicle.Kind() == FAttitude::Air;
	Field = 70;
	Near = 0;
	bOwnShown = false;
	if (View != EView::Chase)
	{
		bFollowing = false;
	}
	if (View == EView::Cockpit)
	{
		// The pilot leans with the cockpit, but less than the vehicle does, and holds the head a little straighter still
		const FRotator Lean = Vehicle.Lean();
		Cabin = FRotator(0.4 * Lean.Pitch, Points, 0.6 * Lean.Roll);
		Way = FRotator(0.8 * Cabin.Pitch - 2 - 0.3 * (Tilt - 25), Points, 0.8 * Cabin.Roll);
		Eye = At + FRotator(0, Points, 0).RotateVector(bAir ? FVector(0, 0, 35) : Vehicle.Kind() == FAttitude::Water ? FVector(40, 0, 190) : FVector(200, -40, 200));
		Field = 90;
		Near = 450;
	}
	else if (View == EView::Chase)
	{
		// Gliding after it, and round it when it turns
		const double Full = bAir ? 500 : 1300;
		if (!bFollowing || FVector::Dist(Behind, At) > 5000)
		{
			Behind = At;
			Yaw = Points;
			Rope = Full;
			bFollowing = true;
		}
		Behind = FMath::Lerp(At, Behind, FMath::Exp(-Seconds / 0.12));
		Yaw += FMath::FindDeltaAngleDegrees(Yaw, Points) * (1 - FMath::Exp(-Seconds / 0.35));
		const FVector Back = -FRotator(-FMath::Clamp(14 + 0.6 * (Tilt - 25), 2.0, 60.0), Yaw, 0).Vector();
		// Not through a wall or a tree: closer at once, and back again slowly
		double Clear = Full;
		FHitResult Hit;
		FCollisionQueryParams Look;
		Look.bTraceComplex = true;
		if (Vehicle.GetWorld()->LineTraceSingleByChannel(Hit, Behind + Back * 60, Behind + Back * (Full + 40), ECC_Visibility, Look))
		{
			Clear = FMath::Max(120.0, 60 + Hit.Distance - 40);
		}
		Rope = FMath::Min(Clear, FMath::Lerp(Full, Rope, FMath::Exp(-Seconds / 0.6)));
		Eye = Behind + Back * Rope;
		if (Place)
		{
			Eye.Z = FMath::Max(Eye.Z, Place->GroundAt(Eye.X, Eye.Y) + 50);
		}
		Way = (Behind + FVector(0, 0, 0.12 * Rope) - Eye).Rotation();
		Near = Full + (bAir ? 150 : 500);
		bOwnShown = true;
	}
	else
	{
		Eye = At;
		Way = FRotator(View == EView::Down ? -90 : -Tilt, Points, 0);
	}
}
